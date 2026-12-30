package fi.digitraffic.tis.vaco.http;

import com.google.common.annotations.VisibleForTesting;
import fi.digitraffic.http.HttpClient;
import fi.digitraffic.http.HttpClientException;
import fi.digitraffic.tis.vaco.credentials.CredentialsService;
import fi.digitraffic.tis.vaco.credentials.model.Credentials;
import fi.digitraffic.tis.vaco.credentials.model.HttpBasicAuthenticationDetails;
import fi.digitraffic.tis.vaco.db.model.CredentialsRecord;
import fi.digitraffic.tis.vaco.entries.EntryService;
import fi.digitraffic.tis.vaco.featureflags.FeatureFlagsService;
import fi.digitraffic.tis.vaco.http.model.DownloadResponse;
import fi.digitraffic.tis.vaco.http.model.ImmutableDownloadResponse;
import fi.digitraffic.tis.vaco.http.model.ImmutableNotificationResponse;
import fi.digitraffic.tis.vaco.http.model.NotificationResponse;
import fi.digitraffic.tis.vaco.queuehandler.model.Entry;
import fi.digitraffic.tis.vaco.rules.RuleExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * VACO service's internal HTTP client with service specific specializations.
 */
public class VacoHttpClient {

    private final Logger logger = LoggerFactory.getLogger(getClass());

    private final HttpClient httpClient;

    private final CredentialsService credentialsService;

    private final EntryService entryService;

    private final FeatureFlagsService featureFlagsService;

    private static final String NO_CACHE = "no-cache";

    private static final long NO_SIZE_LIMIT = Long.MAX_VALUE;

    public VacoHttpClient(HttpClient httpClient,
                          CredentialsService credentialsService,
                          EntryService entryService,
                          FeatureFlagsService featureFlagsService) {
        this.httpClient = Objects.requireNonNull(httpClient);
        this.credentialsService = Objects.requireNonNull(credentialsService);
        this.entryService = Objects.requireNonNull(entryService);
        this.featureFlagsService = Objects.requireNonNull(featureFlagsService);
    }

    /**
     * Downloads an entry feed, applying the entry's credentials and ETag handling. The body size is not limited; see
     * {@link #downloadWithLimit} for a capped download without entry handling.
     */
    public CompletableFuture<DownloadResponse> downloadFile(Path targetFilePath,
                                                            String uri,
                                                            Entry entry,
                                                            Map<String, String> extraRequestHeaders) {
        logger.info("Downloading {}/{} to {} (eTag {})", entry.publicId(), uri, targetFilePath, entry.etag());

        Map<String, String> requestHeaders = new HashMap<>();

        requestHeaders.put("Accept", "*/*");

        requestHeaders.put("Cache-Control", NO_CACHE);
        requestHeaders.put("Pragma", NO_CACHE);

        if (!featureFlagsService.isFeatureFlagEnabled("tasks.prepareDownload.skipDownloadOnStaleETag")) {
            logger.debug("Skipping If-None-Match header setting for {}/{} due to feature flag 'tasks.prepareDownload.skipDownloadOnStaleETag' being disabled", entry.publicId(), uri);
        } else if (entry.etag() != null && !entry.etag().isEmpty()) {
            requestHeaders.put("If-None-Match", entry.etag());
        }

        if (extraRequestHeaders != null) {
            extraRequestHeaders.keySet().forEach(key -> {
                requestHeaders.put(key, extraRequestHeaders.get(key));
            });
        }

        Map<String, String> credentialHeaders = entry.credentials() != null
            ? addAuthorizationHeader(entry.credentials())
            : addAuthorizationHeaderAutomatically(entry.businessId(), uri, entry);

        if (credentialHeaders.containsKey("Authorization") && isHttpScheme(uri)) {
            // never send credentials over an unencrypted connection: the server may redirect to https, and the
            // JDK drops the Authorization header on a scheme change
            logger.warn("Refusing to send credentials of entry {} to host {} over http", entry.publicId(), hostOf(uri));
            return CompletableFuture.completedFuture(ImmutableDownloadResponse.builder()
                .result(DownloadResponse.Result.CREDENTIALS_REQUIRE_HTTPS)
                .build());
        }
        requestHeaders.putAll(credentialHeaders);

        return executeDownload(targetFilePath, uri, requestHeaders, NO_SIZE_LIMIT);
    }

    /**
     * Tells whether the URI scheme is {@code http}, compared case-insensitively. A URI without scheme is not.
     */
    public static boolean isHttpScheme(String uri) {
        try {
            return "http".equalsIgnoreCase(URI.create(uri.trim()).getScheme());
        } catch (IllegalArgumentException _) {
            return uri.trim().regionMatches(true, 0, "http://", 0, 7);
        }
    }

    private static String hostOf(String uri) {
        try {
            String host = URI.create(uri.trim()).getHost();
            return host != null ? host : "unknown";
        } catch (IllegalArgumentException _) {
            return "unknown";
        }
    }

    /**
     * Downloads a file without entry credentials or ETag handling, limited to {@code maxBytes} (inclusive). If the
     * body is larger, the returned future completes exceptionally with a {@link RuleExecutionException} and the target
     * file may be left partly written, so the caller must clean it up.
     */
    public CompletableFuture<DownloadResponse> downloadWithLimit(Path targetFilePath, String uri, long maxBytes) {
        logger.info("Downloading {} to {}", uri, targetFilePath);

        Map<String, String> requestHeaders = new HashMap<>();
        requestHeaders.put("Accept", "*/*");
        requestHeaders.put("Cache-Control", NO_CACHE);
        requestHeaders.put("Pragma", NO_CACHE);

        return executeDownload(targetFilePath, uri, requestHeaders, maxBytes);
    }

    private CompletableFuture<DownloadResponse> executeDownload(Path targetFilePath,
                                                                 String uri,
                                                                 Map<String, String> requestHeaders,
                                                                 long maxBytes) {
        try {
            HttpRequest request = httpClient.get(uri, requestHeaders);
            HttpResponse.BodyHandler<InputStream> bodyHandler = HttpResponse.BodyHandlers.ofInputStream();

            ImmutableDownloadResponse.Builder resp = ImmutableDownloadResponse.builder();

            return httpClient.send(request, bodyHandler).thenApply(response -> {

                response.headers().firstValue("ETag").ifPresent(resp::etag);

                logger.info("Response for {} resulted in HTTP status {}", uri, response.statusCode());

                try (InputStream body = response.body()) {
                    if (response.statusCode() == 304) {
                        return resp.result(DownloadResponse.Result.NOT_MODIFIED).build();
                    } else {
                        copyWithSizeLimit(body, targetFilePath, maxBytes);
                        return resp.result(DownloadResponse.Result.OK).body(targetFilePath).build();
                    }
                } catch (IOException e) {
                    throw new RuleExecutionException("Failed to write download stream of " + uri + " into file " + targetFilePath, e);
                }
            });
        } catch (HttpClientException e) {
            logger.warn("HTTP execution failure for %s".formatted(uri), e);
            return CompletableFuture.completedFuture(ImmutableDownloadResponse.builder().result(DownloadResponse.Result.FAILED_DOWNLOAD).build());
        }
    }

    @VisibleForTesting
    static void copyWithSizeLimit(InputStream in, Path target, long maxBytes) throws IOException {
        try (OutputStream out = Files.newOutputStream(target)) {
            byte[] buffer = new byte[8192];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new IOException("Download of " + target + " exceeded maximum allowed size of " + maxBytes + " bytes");
                }
                out.write(buffer, 0, read);
            }
        }
    }

    @VisibleForTesting
    protected Map<String, String> addAuthorizationHeader(String credentials) {

        Map<String,String> extraHeaders = new HashMap<>();

        Optional<Credentials> entryCredentials = credentialsService.findByPublicId(credentials);

        entryCredentials.ifPresent(c -> {
            extraHeaders.putAll(setHeaders(c));
        });

        return extraHeaders;
    }

    @VisibleForTesting
    public Map<String, String> addAuthorizationHeaderAutomatically(String businessId, String uri, Entry entry) {

        Map<String,String> extraHeaders = new HashMap<>();

        Optional<Credentials> matchingCredentials = credentialsService.findMatchingCredentials(businessId, uri);

        if (matchingCredentials.isPresent()) {
            Optional<CredentialsRecord> credentialsRecord = credentialsService.findCredentialsRecordByPublicId(matchingCredentials.get().publicId());

            if (credentialsRecord.isPresent()){
                boolean entryUpdated = entryService.updateCredentials(entry, credentialsRecord.get().id());
                if (entryUpdated) {
                    logger.info("Entry {} updated to contain credentials", entry.publicId());
                }
            }
            logger.info("Credentials {} set to entry {} based on url pattern", matchingCredentials.get().publicId(), entry.publicId());
            extraHeaders.putAll(setHeaders(matchingCredentials.get()));
        }
        return  extraHeaders;

    }

    private Map<String, String> setHeaders(Credentials credentials) {

        Map<String,String> extraHeaders = new HashMap<>();

        switch (credentials.details()) {
            case HttpBasicAuthenticationDetails httpBasic -> {
                String auth = httpBasic.userId() + ":" + httpBasic.password();
                extraHeaders.put("Authorization", "Basic " + Base64.getEncoder().encodeToString(auth.getBytes()));
                return extraHeaders;
            }
            case null -> logger.warn("Credentials {} don't contain authentication details ", credentials.publicId());
            default -> logger.warn("Unhandled credentials sub type {}", credentials.details().getClass());
        }
        return extraHeaders;
    }

    public CompletableFuture<NotificationResponse> sendWebhook(String uri, byte[] eventPayload) {
        // "Sending webhook to" and "Webhook delivery failed" are matched by CloudWatch metric filters, keep the prefixes stable
        // and do not reuse these phrases in other log messages
        logger.info("Sending webhook to {}", uri);

        try {
            Map<String, String> requestHeaders = httpClient.headers();
            HttpRequest request = httpClient.post(uri, requestHeaders, eventPayload);
            HttpResponse.BodyHandler<byte[]> bodyHandler = HttpResponse.BodyHandlers.ofByteArray();

            return httpClient.send(request, bodyHandler).whenComplete((response, error) -> {
                if (error != null) {
                    logger.warn("Webhook delivery failed for {}", uri, error);
                } else if (!NotificationResponse.isSuccess(response.statusCode())) {
                    logger.warn("Webhook delivery failed for {}: HTTP status {}", uri, response.statusCode());
                }
            }).thenApply(response -> {
                ImmutableNotificationResponse.Builder resp = ImmutableNotificationResponse.builder();
                resp.response(response.body());
                resp.statusCode(response.statusCode());

                logger.info("Response for {} resulted in HTTP status {}", uri, response.statusCode());

                return resp.build();
            });
        } catch (HttpClientException e) {
            logger.warn("Webhook delivery failed for {}", uri, e);
            return CompletableFuture.completedFuture(ImmutableNotificationResponse.builder().build());
        }
    }
}
