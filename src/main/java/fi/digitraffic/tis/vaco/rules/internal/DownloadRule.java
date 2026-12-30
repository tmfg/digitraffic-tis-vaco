package fi.digitraffic.tis.vaco.rules.internal;

import tools.jackson.databind.ObjectMapper;
import fi.digitraffic.tis.aws.s3.ImmutableS3Path;
import fi.digitraffic.tis.aws.s3.S3Client;
import fi.digitraffic.tis.aws.s3.S3Path;
import fi.digitraffic.tis.utilities.Archiver;
import fi.digitraffic.tis.utilities.Streams;
import fi.digitraffic.tis.utilities.TempFiles;
import fi.digitraffic.tis.utilities.model.ProcessingState;
import fi.digitraffic.tis.vaco.aws.S3Artifact;
import fi.digitraffic.tis.vaco.configuration.VacoProperties;
import fi.digitraffic.tis.vaco.configuration.FinaviaApi;
import fi.digitraffic.tis.vaco.entries.EntryService;
import fi.digitraffic.tis.vaco.entries.model.Status;
import fi.digitraffic.tis.vaco.featureflags.FeatureFlagsService;
import fi.digitraffic.tis.vaco.findings.FindingService;
import fi.digitraffic.tis.vaco.findings.model.Finding;
import fi.digitraffic.tis.vaco.findings.model.FindingSeverity;
import fi.digitraffic.tis.vaco.findings.model.ImmutableFinding;
import fi.digitraffic.tis.vaco.http.VacoHttpClient;
import fi.digitraffic.tis.vaco.http.model.DownloadResponse;
import fi.digitraffic.tis.vaco.process.TaskService;
import fi.digitraffic.tis.vaco.process.model.Task;
import fi.digitraffic.tis.vaco.queuehandler.model.Entry;
import fi.digitraffic.tis.vaco.rules.Rule;
import fi.digitraffic.tis.vaco.rules.RuleExecutionException;
import fi.digitraffic.tis.vaco.rules.model.ImmutableResultMessage;
import fi.digitraffic.tis.vaco.rules.model.ResultMessage;
import fi.digitraffic.tis.vaco.rules.model.gbfs.Discovery;
import fi.digitraffic.tis.vaco.ruleset.model.TransitDataFormat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

@Component
public class DownloadRule implements Rule<Entry, ResultMessage> {
    public static final String PREPARE_DOWNLOAD_TASK = "prepare.download";
    private final EntryService entryService;
    private final FeatureFlagsService featureFlagsService;

    private final Logger logger = LoggerFactory.getLogger(getClass());
    private final ObjectMapper objectMapper;
    private final TaskService taskService;
    private final VacoProperties vacoProperties;
    private final VacoHttpClient httpClient;
    private final S3Client s3Client;
    private final FindingService findingService;

    public DownloadRule(ObjectMapper objectMapper, TaskService taskService,
                        VacoProperties vacoProperties,
                        VacoHttpClient httpClient,
                        S3Client s3Client,
                        FindingService findingService, EntryService entryService,
                        FeatureFlagsService featureFlagsService) {
        this.objectMapper = Objects.requireNonNull(objectMapper);
        this.taskService = Objects.requireNonNull(taskService);
        this.vacoProperties = Objects.requireNonNull(vacoProperties);
        this.httpClient = Objects.requireNonNull(httpClient);
        this.s3Client = Objects.requireNonNull(s3Client);
        this.findingService = Objects.requireNonNull(findingService);
        this.entryService = Objects.requireNonNull(entryService);
        this.featureFlagsService = Objects.requireNonNull(featureFlagsService);
    }

    @Override
    public CompletableFuture<ResultMessage> execute(Entry entry) {
        return CompletableFuture.supplyAsync(() -> {
            Optional<Task> task = taskService.findTask(entry.publicId(), PREPARE_DOWNLOAD_TASK);
            return task.map(t -> {
                Task tracked = taskService.trackTask(entry, t, ProcessingState.START);
                Path tempDirPath = TempFiles.getTaskTempDirectory(vacoProperties, entry, tracked);

                S3Path ruleBasePath = S3Artifact.getRuleDirectory(entry.publicId(), PREPARE_DOWNLOAD_TASK, PREPARE_DOWNLOAD_TASK);
                S3Path ruleS3Input = ruleBasePath.resolve("input");
                S3Path ruleS3Output = ruleBasePath.resolve("output");

                try {
                    // download: maybe fetch files and validate it
                    Optional<S3Path> result = download(entry, tempDirPath, tracked);

                    // inspect result: did download result in file(s) in S3?
                    String downloadedFilePackage = "result";
                    Map<String, List<String>> uploadedFiles = Map.of();
                    if (result.isPresent()) {
                        S3Path s3Path = result.get();
                        uploadedFiles = Map.of(s3Path.asUri(vacoProperties.s3PackagesBucket()), List.of(downloadedFilePackage));
                    } else {
                        // did not produce file but that might be intended (e.g. ETag results in 304), cancel task
                        taskService.markStatus(entry, tracked, Status.CANCELLED);
                    }

                    // generic response:
                    return ImmutableResultMessage.builder()
                        .entryId(entry.publicId())
                        .taskId(tracked.id())
                        .ruleName(PREPARE_DOWNLOAD_TASK)
                        .inputs(ruleS3Input.asUri(vacoProperties.s3ProcessingBucket()))
                        .outputs(ruleS3Output.asUri(vacoProperties.s3ProcessingBucket()))
                        .uploadedFiles(uploadedFiles)
                        .build();
                }  catch (Exception e) {
                    logger.warn("Caught unrecoverable exception during file download in entry {} in task {}", entry.publicId(), tracked.name(), e);
                    taskService.markStatus(entry, tracked, Status.FAILED);
                    return ImmutableResultMessage.builder()
                        .entryId(entry.publicId())
                        .taskId(tracked.id())
                        .ruleName(PREPARE_DOWNLOAD_TASK)
                        .inputs(ruleS3Input.asUri(vacoProperties.s3ProcessingBucket()))
                        .outputs(ruleS3Output.asUri(vacoProperties.s3ProcessingBucket()))
                        .uploadedFiles(Map.of())
                        .build();
                } finally {
                    logger.info("Cleaning up temp files from temp directory {} for EntryId {}", tempDirPath, entry.publicId());
                    try (Stream<Path> tempFiles = Files.walk(tempDirPath)) {
                        tempFiles.sorted(Comparator.reverseOrder())
                            .forEach(path -> {
                                try {
                                    Files.deleteIfExists(path);
                                } catch (IOException ignored) {
                                    /* ignored on purpose */
                                }
                            });
                    } catch (IOException ignored) {
                        /* ignored on purpose */
                    }
                }
            }).orElseThrow();
        });
    }

    private Optional<S3Path> download(Entry entry, Path tempDirPath, Task tracked) {
        if (shouldDownload(entry)) {
            CompletableFuture<Optional<Path>> feedData;

            if (TransitDataFormat.GBFS.fieldName().equalsIgnoreCase(entry.format())) {
                // GBFS feed is a directive pointing out to more files, so need to download them all separately and build a ZIP
                feedData = downloadFile(entry, tracked, tempDirPath, "json", null)
                    .thenCompose(downloadGbfsDiscovery(entry, tracked, tempDirPath));
            } else if (TransitDataFormat.SSIM.fieldName().equalsIgnoreCase(entry.format())) {
                // We only support a single SSIM dataset from Finavia:
                if (!FinaviaApi.isEntryUrlFinaviaSSIMEndpoint(entry.url())) {
                    logger.error("An unsupported URL encountered for SSIM entry {}", entry.url());
                    return Optional.empty();
                }

                feedData = downloadFile(entry, tracked, tempDirPath, "txt", vacoProperties.finavia().requestHeaders())
                    .thenApply(DownloadResponse::body)
                    .thenApply(packageSsimTextIntoZip(entry, tempDirPath));;
            } else {
                // by default we assume single ZIP files; VACO UI btw expects a zip package as well
                feedData = downloadFile(entry, tracked, tempDirPath, "zip", null)
                    .thenApply(DownloadResponse::body);
            }

            return feedData.thenCompose(validateZip(tracked))
                .thenApply(track(entry, tracked, ProcessingState.UPDATE))
                .thenCompose(uploadToS3(entry, tracked))
                .join();
        } else {
            return Optional.empty();
        }
    }

    private CompletableFuture<DownloadResponse> downloadFile(Entry entry, Task tracked, Path tempDirPath, String fileExtension, Map<String, String> extraRequestHeaders) {
        return httpClient.downloadFile(
                TempFiles.getTaskTempFile(tempDirPath, entry.format() + "." + fileExtension),
                entry.url(),
                entry,
                extraRequestHeaders)
            .thenApply(updateEtag(entry))
            .thenApply(reportResult(entry, tracked));
    }

    private Function<DownloadResponse, DownloadResponse> reportResult(Entry entry, Task task) {
        return downloadResponse -> {
            if (downloadResponse.result().equals(DownloadResponse.Result.NOT_MODIFIED)) {
                Optional<Finding> finding = createFinding(entry, task, downloadResponse.result());
                finding.ifPresent(findingService::reportFinding);
            }
            return failOnBlockedCredentials(entry, task).apply(downloadResponse);
        };
    }

    /**
     * Reports an error finding and fails the task when the download was refused because credentials would have been
     * sent over http.
     */
    private Function<DownloadResponse, DownloadResponse> failOnBlockedCredentials(Entry entry, Task task) {
        return downloadResponse -> {
            if (downloadResponse.result().equals(DownloadResponse.Result.CREDENTIALS_REQUIRE_HTTPS)) {
                createFinding(entry, task, downloadResponse.result()).ifPresent(findingService::reportFinding);
                throw new RuleExecutionException("Credentials require an https:// URL, download of entry " + entry.publicId() + " was refused");
            }
            return downloadResponse;
        };
    }

    private Optional<Finding> createFinding(Entry entry, Task task, DownloadResponse.Result result){

        return Optional.of(ImmutableFinding.builder()
            .publicId(entry.publicId())
            .taskId(task.id())
            .source("prepare.download")
            .source(task.name())
            .message(String.valueOf(result))
            .severity(FindingSeverity.ERROR)
            .build());
    }

    /**
     * Update current entry's etag if one was present in download to allow detection of stale/updated etags for further
     * runs based on context link, if any.
     *
     * @param entry Entry to update.
     * @return the same response, unmodified
     */
    private Function<DownloadResponse, DownloadResponse> updateEtag(Entry entry) {
        return downloadResponse -> {
            downloadResponse.etag().ifPresent(etag -> entryService.updateEtag(entry, etag));
            return downloadResponse;
        };
    }

    private boolean shouldDownload(Entry entry) {
        if (!featureFlagsService.isFeatureFlagEnabled("tasks.prepareDownload.skipDownloadOnStaleETag")) {
            logger.info("Feature flag 'tasks.prepareDownload.skipDownloadOnStaleETag' is currently disabled, ETags will not be used to skip stale downloads for entry {}/context {}/ETag {}", entry.publicId(), entry.context(), entry.etag());
            return true;
        } else {
            if (entry.context() != null && entry.etag() != null) {
                Optional<Entry> previousEntry = entryService.findLatestEntryForContext(entry.businessId(), entry.context());
                if (previousEntry.isPresent() && previousEntry.get().etag().equals(entry.etag())) {
                    logger.info("Entry {} with context '{}' has same ETag '{}' as its predecessor, skipping download", entry.publicId(), entry.context(), entry.etag());
                    return false;
                }
            }
            return true;
        }
    }

    private Function<DownloadResponse, CompletionStage<Optional<Path>>> downloadGbfsDiscovery(Entry entry, Task tracked, Path tempDirPath) {
        return discoveryFile -> {
            if (discoveryFile.body().isPresent()) {
                try {
                    Path discoveryDir = Files.createDirectories(tempDirPath.resolve("discovery"));
                    Discovery discovery = objectMapper.readValue(discoveryFile.body().get().toFile(), Discovery.class);

                    List<CompletableFuture<DownloadResponse>> contents = Streams.flatten(discovery.data().values(), Map::values)
                        .flatten(Function.identity())
                        .map(feed -> httpClient.downloadFile(
                            TempFiles.getTaskTempFile(discoveryDir, feed.name() + ".json"),
                            feed.url(), entry, null)
                            .thenApply(failOnBlockedCredentials(entry, tracked)))
                        .filter(Objects::nonNull)
                        .toList();

                    CompletableFuture<Void> all = CompletableFuture.allOf(contents.toArray(new CompletableFuture[0]));
                    return all.thenApply(v -> {
                        Path finalFile = TempFiles.getTaskTempFile(tempDirPath, entry.format() + ".zip");
                        try {
                            Archiver.createZip(discoveryDir, finalFile);
                        } catch (IOException e) {
                            throw new RuleExecutionException("Could not create ZIP archive for GBFS content", e);
                        }
                        return Optional.of(finalFile);
                    });
                } catch (IOException e) {
                    logger.warn("Failed to deserialize assumed GBFS content", e);
                    return CompletableFuture.completedFuture(Optional.empty());
                }
            } else {
                logger.info("GBFS discovery file not present");
                return CompletableFuture.completedFuture(Optional.empty());
            }
        };
    }

    private Function<Optional<Path>, Optional<Path>> packageSsimTextIntoZip(Entry entry, Path tempDirPath) {
        return downloadResponse -> downloadResponse.map(txtFile -> {
            try {
                Path stagingDir = Files.createDirectories(tempDirPath.resolve("ssim-package"));
                Path stagedTxt = stagingDir.resolve(entry.format() + ".txt");
                Files.copy(txtFile, stagedTxt, java.nio.file.StandardCopyOption.REPLACE_EXISTING);

                Path zipFile = TempFiles.getTaskTempFile(tempDirPath, entry.format() + ".zip");
                Archiver.createZip(stagingDir, zipFile);
                return zipFile;
            } catch (IOException e) {
                throw new RuleExecutionException("Could not package SSIM text response into ZIP", e);
            }
        });
    }

    private <T> Function<T, T> track(Entry entry, Task task, ProcessingState state) {
        return t -> {
            taskService.trackTask(entry, task, state);
            return t;
        };
    }

    /**
     * Ensure the downloaded file is a valid ZIP file, e.g. not partial, corrupted or complete nonsense.
     * <p>
     * Original from <a href="https://stackoverflow.com/a/17222756/44523">StackOverflow</a> by Nikhil Das Nomula,
     * licensed under CC BY-SA 3.0.
     *
     * @return Composable function which returns the input as is if it represents a valid ZIP file, empty otherwise
     */
    private Function<Optional<Path>, CompletableFuture<Optional<Path>>> validateZip(Task task) {
        return path -> {
            if (path.isPresent()) {
                File file = path.get().toFile();

                try (ZipFile zipfile = new ZipFile(file)) {
                    Enumeration<? extends ZipEntry> entries = zipfile.entries();
                    while (entries.hasMoreElements()) {
                        ZipEntry ze = entries.nextElement();
                        // if it throws an exception fetching any of the following then we know the file is corrupted.
                        try (InputStream fileContent = zipfile.getInputStream(ze)) {
                             ze.getCrc();
                             ze.getCompressedSize();
                             ze.getName();
                        }
                    }
                    return CompletableFuture.completedFuture(path);
                } catch (IOException e) {
                    findingService.reportFinding(ImmutableFinding.of(task.id(), null, PREPARE_DOWNLOAD_TASK, e.getMessage(), "ERROR"));
                    return CompletableFuture.completedFuture(Optional.empty());
                }
            } else {
                return CompletableFuture.completedFuture(Optional.empty());
            }
        };
    }

    private Function<Optional<Path>, CompletableFuture<Optional<S3Path>>> uploadToS3(Entry entry, Task task) {
        return path -> {
            if (path.isPresent()) {
                Path localPath = path.get();
                S3Path s3TargetPath = ImmutableS3Path.of(List.of(entry.publicId(), Objects.requireNonNull(task.publicId()), entry.format() + ".zip"));

                return s3Client.uploadFile(vacoProperties.s3PackagesBucket(), s3TargetPath, localPath)
                    .thenApply(track(entry, task, ProcessingState.UPDATE))
                    .thenApply(u -> Optional.of(s3TargetPath));  // NOTE: There's probably something useful in the `u` parameter
            } else {
                return CompletableFuture.completedFuture(Optional.empty());
            }
        };
    }
}
