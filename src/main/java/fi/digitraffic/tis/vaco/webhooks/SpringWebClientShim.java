package fi.digitraffic.tis.vaco.webhooks;

import tools.jackson.databind.JsonNode;
import fi.digitraffic.http.HttpClientException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/**
 * Simple delegate to allow for easier mocking.
 */
@Component
public class SpringWebClientShim {
    private final Logger logger = LoggerFactory.getLogger(getClass());
    private final WebClient httpClient;

    public SpringWebClientShim(WebClient httpClient) {
        this.httpClient = httpClient;
    }

    public <T> Optional<JsonNode> executeRequest(HttpMethod method, String uri, Map<String, String> headers) {
        return executeRequest(method, uri, headers, Optional.empty(), null);
    }

    /**
     * @param timeout longest time to wait for the complete answer. A request that does not finish in time fails with
     *                {@link HttpClientException}.
     */
    public Optional<JsonNode> executeRequest(HttpMethod method, String uri, Map<String, String> headers, Duration timeout) {
        return executeRequest(method, uri, headers, Optional.empty(), timeout);
    }

    public <T> Optional<JsonNode> executeRequest(HttpMethod method, String uri, Map<String, String> headers, Optional<T> body) {
        return executeRequest(method, uri, headers, body, null);
    }

    private <T> Optional<JsonNode> executeRequest(HttpMethod method,
                                                  String uri,
                                                  Map<String, String> headers,
                                                  Optional<T> body,
                                                  Duration timeout) {
        try {
            logger.info("Executing request [{} {}]", method, uri);
            WebClient.RequestBodySpec requestSpec = httpClient.method(method)
                .uri(uri)
                .accept(MediaType.APPLICATION_JSON)
                .headers(requestHeaders -> headers.forEach(requestHeaders::set));

            WebClient.RequestHeadersSpec<?> request;
            if (body.isPresent()) {
                T requestBody = body.get();
                logger.debug("Will send request body {}", requestBody);
                request = requestSpec.bodyValue(requestBody);
            } else {
                request = requestSpec;
            }

            Mono<JsonNode> response = request
                .retrieve()
                .toEntity(JsonNode.class)
                .flatMap(entity -> {
                    HttpStatusCode statusCode = entity.getStatusCode();
                    logger.debug("HTTP {} {} returned {}", method, uri, statusCode.value());
                    if (statusCode.is2xxSuccessful()) {
                        return Mono.justOrEmpty(entity.getBody());
                    } else {
                        return Mono.empty();
                    }
                });
            if (timeout != null) {
                response = response.timeout(timeout);
            }
            return response.blockOptional();
        } catch (Exception e) {
            throw new HttpClientException("Failed to execute request " + method + " " + uri, e);
        }
    }
}
