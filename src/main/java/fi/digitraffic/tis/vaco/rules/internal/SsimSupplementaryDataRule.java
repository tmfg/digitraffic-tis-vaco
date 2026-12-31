package fi.digitraffic.tis.vaco.rules.internal;

import fi.digitraffic.tis.aws.s3.ImmutableS3Path;
import fi.digitraffic.tis.aws.s3.S3Client;
import fi.digitraffic.tis.aws.s3.S3Path;
import fi.digitraffic.tis.utilities.Archiver;
import fi.digitraffic.tis.utilities.TempFiles;
import fi.digitraffic.tis.utilities.model.ProcessingState;
import fi.digitraffic.tis.vaco.aws.S3Artifact;
import fi.digitraffic.tis.vaco.configuration.VacoProperties;
import fi.digitraffic.tis.vaco.entries.model.Status;
import fi.digitraffic.tis.vaco.exports.ExportsService;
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
import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBElement;
import jakarta.xml.bind.JAXBException;
import jakarta.xml.bind.Marshaller;
import org.rutebanken.netex.model.PublicationDeliveryStructure;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Fetches air stop places and operators needed for SSIM data validation / conversion.
 * It's okay not to use cache since the SSIM processing is expected to be triggered once day
 */
@Component
public class SsimSupplementaryDataRule implements Rule<Entry, ResultMessage> {
    public static final String PREPARE_SSIM_SUPPLEMENTARY_DATA_TASK = "prepare.ssimSupplementaryData";

    private final Logger logger = LoggerFactory.getLogger(getClass());

    private final TaskService taskService;
    private final VacoProperties vacoProperties;
    private final S3Client s3Client;
    private final VacoHttpClient vacoHttpClient;
    private final FindingService findingService;
    private final ExportsService exportsService;

    public SsimSupplementaryDataRule(TaskService taskService,
                                     VacoProperties vacoProperties,
                                     S3Client s3Client,
                                     VacoHttpClient vacoHttpClient,
                                     FindingService findingService,
                                     ExportsService exportsService) {
        this.taskService = Objects.requireNonNull(taskService);
        this.vacoProperties = Objects.requireNonNull(vacoProperties);
        this.s3Client = Objects.requireNonNull(s3Client);
        this.vacoHttpClient = Objects.requireNonNull(vacoHttpClient);
        this.findingService = Objects.requireNonNull(findingService);
        this.exportsService = Objects.requireNonNull(exportsService);
    }

    @Override
    public CompletableFuture<ResultMessage> execute(Entry entry) {
        return CompletableFuture.supplyAsync(() -> {
            Optional<Task> task = taskService.findTask(entry.publicId(), PREPARE_SSIM_SUPPLEMENTARY_DATA_TASK);
            return task.map(t -> {
                logger.info("Starting to prepare the supplementary data for SSIM entry {} processing", entry);
                Task tracked = taskService.trackTask(entry, t, ProcessingState.START);
                Path tempDirPath = TempFiles.getTaskTempDirectory(vacoProperties, entry, tracked);

                S3Path ruleBasePath = S3Artifact.getRuleDirectory(entry.publicId(), PREPARE_SSIM_SUPPLEMENTARY_DATA_TASK, PREPARE_SSIM_SUPPLEMENTARY_DATA_TASK);
                S3Path ruleS3Input = ruleBasePath.resolve("input");
                S3Path ruleS3Output = ruleBasePath.resolve("output");

                try {
                    // Download stops:
                    DownloadResponse airStopsDataResponse = downloadStops(entry, tracked, tempDirPath);
                    Optional<Path> airStopsData = airStopsDataResponse.body();
                    if (airStopsDataResponse.result() != DownloadResponse.Result.OK || airStopsDataResponse.body().isEmpty() || airStopsData.isEmpty()) {
                        logger.error("Failed to download air stops and quays data, result was {}", airStopsDataResponse.result());
                        taskService.markStatus(entry, tracked, Status.CANCELLED);
                        throw new RuntimeException("Failed to download air stops and quays data");
                    }

                    // Prepare operators.xml
                    JAXBElement<PublicationDeliveryStructure> operatorsData = exportsService.netexOperators(true);
                    Path operatorsFile;
                    try {
                        operatorsFile = writeOrganisations("operators.xml", tempDirPath, operatorsData);
                        logger.info("Operators data for SSIM entry {} has now been collected", entry.publicId());
                    } catch (JAXBException e) {
                        logger.error("Failed to marshall operators for SSIM entry {}", entry.publicId());
                        taskService.markStatus(entry, tracked, Status.CANCELLED);
                        throw new RuntimeException(e);
                    }

                    // Prepare authorities.xml:
                    JAXBElement<PublicationDeliveryStructure> authoritiesData = exportsService.netexAuthorities();
                    Path authoritiesFile;
                    try {
                        authoritiesFile = writeOrganisations("authorities.xml", tempDirPath, authoritiesData);
                        logger.info("Authorities data for SSIM entry {} has now been collected", entry.publicId());
                    } catch (JAXBException e) {
                        logger.error("Failed to marshall authorities for SSIM entry {}", entry.publicId());
                        taskService.markStatus(entry, tracked, Status.CANCELLED);
                        throw new RuntimeException(e);
                    }

                    // Time to zip everything
                    Path ssimSupplementaryData =  packageSsimSupplementaryData(tempDirPath, authoritiesFile, operatorsFile, airStopsData.get());

                    // Time to upload to S3
                    S3Path s3Path = uploadToS3(ssimSupplementaryData, entry, t);

                    // inspect result: did download result in file(s) in S3?
                    String downloadedFilePackage = "result";
                    Map<String, List<String>> uploadedFiles = Map.of(s3Path.asUri(vacoProperties.s3PackagesBucket()), List.of(downloadedFilePackage));

                    // generic response:
                    return ImmutableResultMessage.builder()
                        .entryId(entry.publicId())
                        .taskId(tracked.id())
                        .ruleName(PREPARE_SSIM_SUPPLEMENTARY_DATA_TASK)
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
                        .ruleName(PREPARE_SSIM_SUPPLEMENTARY_DATA_TASK)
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

    private DownloadResponse downloadStops(Entry entry, Task tracked, Path tempDirPath) {
        return vacoHttpClient.downloadFile(
                TempFiles.getTaskTempFile(tempDirPath, "stops.xml"),
                vacoProperties.petiReadApi().sourceUrlWithTransportMode("air"),
                entry,
                null)
            .thenApply(reportResult(entry, tracked))
            //.thenApply(DownloadResponse::body)
            .join();
    }

    private Function<DownloadResponse, DownloadResponse> reportResult(Entry entry, Task task) {
        return downloadResponse -> {
            if (!downloadResponse.result().equals(DownloadResponse.Result.OK)) {
                Finding finding = createFinding(entry, task, downloadResponse.result());
                findingService.reportFinding(finding);
            }
            return downloadResponse;
        };
    }

    private Finding createFinding(Entry entry, Task task, DownloadResponse.Result result){
        return ImmutableFinding.builder()
            .publicId(entry.publicId())
            .taskId(task.id())
            .source(PREPARE_SSIM_SUPPLEMENTARY_DATA_TASK)
            .source(task.name())
            .message(String.valueOf(result))
            .severity(FindingSeverity.ERROR)
            .build();
    }


    private Path writeOrganisations(String fileName, Path tempDirPath, JAXBElement<PublicationDeliveryStructure> operatorsData) throws JAXBException {
        Path operatorsFile = TempFiles.getTaskTempFile(tempDirPath, fileName);
        Marshaller marshaller = NetexJaxbContextHolder.CONTEXT.createMarshaller();
        marshaller.setProperty(Marshaller.JAXB_FORMATTED_OUTPUT, true);
        marshaller.setProperty(Marshaller.JAXB_SCHEMA_LOCATION, "");
        marshaller.marshal(operatorsData, operatorsFile.toFile());
        return operatorsFile;
    }

    private static final class NetexJaxbContextHolder {
        private static final JAXBContext CONTEXT = createContext();

        private static JAXBContext createContext() {
            try {
                return JAXBContext.newInstance(PublicationDeliveryStructure.class);
            } catch (JAXBException e) {
                throw new IllegalStateException("Failed to create JAXB context for NeTEx PublicationDeliveryStructure", e);
            }
        }
    }

    Path packageSsimSupplementaryData(Path tempDirPath, Path authoritiesFile, Path operatorsFile, Path airStopsFile) {
        try {
            Path stagingDir = Files.createDirectories(tempDirPath.resolve("ssim-supplementary-data"));
            Path stagedAuthoritiesFile = stagingDir.resolve("authorities.xml");
            Path stagedOperatorsFile = stagingDir.resolve("operators.xml");
            Path stagedAirStopsFile = stagingDir.resolve("stops.xml");
            Files.copy(airStopsFile, stagedAirStopsFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Files.copy(operatorsFile, stagedOperatorsFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Files.copy(authoritiesFile, stagedAuthoritiesFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);

            Path zipFile = TempFiles.getTaskTempFile(tempDirPath, "supplementaryData.zip");
            Archiver.createZip(stagingDir, zipFile);
            return zipFile;
        } catch (IOException e) {
            throw new RuleExecutionException("Could not package SSIM text response into ZIP", e);
        }
    }

    private <T> Function<T, T> track(Entry entry, Task task, ProcessingState state) {
        return t -> {
            taskService.trackTask(entry, task, state);
            return t;
        };
    }

    private S3Path uploadToS3(Path zipPath, Entry entry, Task task) {
        S3Path s3TargetPath = ImmutableS3Path.of(List.of(entry.publicId(), Objects.requireNonNull(task.publicId()), "ssimSupplementaryData.zip"));
        s3Client.uploadFile(vacoProperties.s3PackagesBucket(), s3TargetPath, zipPath)
            .thenApply(track(entry, task, ProcessingState.UPDATE))
            .thenApply(u -> Optional.of(s3TargetPath))
            .join();
        return s3TargetPath;
    }
}
