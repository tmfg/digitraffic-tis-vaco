package fi.digitraffic.tis.vaco.security;

import com.google.common.base.Ticker;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import fi.digitraffic.tis.vaco.VacoException;
import fi.digitraffic.tis.vaco.webhooks.SpringWebClientShim;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

/**
 * Asks the Trivore ID Management API whether a user is a member of a group. The answer includes membership through a
 * subgroup. The service keeps each answer for five minutes, both member and not member.
 * <p>
 * It keeps no failure. A failed request throws, and the next call asks again. A request that does not finish in five
 * seconds fails in the same way.
 * <p>
 * Spring creates this service only when {@code vaco.trivore.ui-client-id} has a value. A missing
 * {@code vaco.trivoreid.*} setting does not stop VACO from starting. Every lookup then fails, and VACO rejects the user.
 */
@Service
@ConditionalOnProperty("vaco.trivore.ui-client-id")
public class TrivoreGroupMembership {

    static final Duration CACHE_DURATION = Duration.ofMinutes(5);
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);
    private static final int CACHE_SIZE = 1000;

    private final SpringWebClientShim webClient;
    private final String serverUri;
    private final String authorization;
    private final Duration requestTimeout;
    private final LoadingCache<Key, Boolean> cache;

    @Autowired
    public TrivoreGroupMembership(SpringWebClientShim webClient,
                                  @Value("${vaco.trivoreid.server-uri:}") String serverUri,
                                  @Value("${vaco.trivoreid.client-id:}") String clientId,
                                  @Value("${vaco.trivoreid.client-secret:}") String clientSecret) {
        this(webClient, serverUri, clientId, clientSecret, Ticker.systemTicker(), REQUEST_TIMEOUT);
    }

    TrivoreGroupMembership(SpringWebClientShim webClient,
                           String serverUri,
                           String clientId,
                           String clientSecret,
                           Ticker ticker) {
        this(webClient, serverUri, clientId, clientSecret, ticker, REQUEST_TIMEOUT);
    }

    TrivoreGroupMembership(SpringWebClientShim webClient,
                           String serverUri,
                           String clientId,
                           String clientSecret,
                           Ticker ticker,
                           Duration requestTimeout) {
        this.webClient = webClient;
        this.serverUri = serverUri;
        this.requestTimeout = requestTimeout;
        this.authorization = "Basic " + Base64.getEncoder()
            .encodeToString((clientId + ":" + clientSecret).getBytes(StandardCharsets.UTF_8));
        this.cache = CacheBuilder.newBuilder()
            .maximumSize(CACHE_SIZE)
            .expireAfterWrite(CACHE_DURATION)
            .ticker(ticker)
            .build(new CacheLoader<>() {
                @Override
                public Boolean load(Key key) {
                    return fetch(key);
                }
            });
    }

    /**
     * @param userId Trivore ID user id, the {@code sub} claim of a user token
     * @param groupId Trivore ID group id
     * @return true when the Management API lists the group for the user with {@code member=true}
     * @throws VacoException when the Management API request fails
     */
    public boolean isMember(String userId, String groupId) {
        try {
            return cache.getUnchecked(new Key(userId, groupId));
        } catch (RuntimeException e) {
            throw new VacoException("Failed to read the group membership of user " + userId, e);
        }
    }

    private Boolean fetch(Key key) {
        JsonNode memberships = webClient.executeRequest(
                HttpMethod.GET,
                serverUri + "/api/rest/v1/user/" + key.userId() + "/groupmembership",
                Map.of("Authorization", authorization, "Content-Type", "application/json"),
                requestTimeout)
            .orElseThrow(() -> new VacoException("Management API returned no group membership"));
        if (!memberships.isArray()) {
            throw new VacoException("Management API did not return a list of group memberships");
        }
        for (JsonNode membership : memberships) {
            if (key.groupId().equals(membership.path("id").asString())
                && membership.path("member").asBoolean(false)) {
                return true;
            }
        }
        return false;
    }

    private record Key(String userId, String groupId) {}
}
