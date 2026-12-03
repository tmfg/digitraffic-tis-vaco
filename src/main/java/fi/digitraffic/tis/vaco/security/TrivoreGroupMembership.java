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
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * Asks the Trivore ID Management API for the groups of a user. The answer includes membership through a subgroup. The
 * service keeps the group list of each user for five minutes. One request serves {@link #isMember} and
 * {@link #businessIds}.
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
    private final LoadingCache<String, List<Group>> cache;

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
                public List<Group> load(String userId) {
                    return fetch(userId);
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
        return groups(userId).stream().anyMatch(g -> g.member() && groupId.equals(g.id()));
    }

    /**
     * @param userId Trivore ID user id, the {@code sub} claim of a user token
     * @return the non-blank {@code customFields.businessId} of each group with {@code member=true}, in the order of
     *         the Management API answer
     * @throws VacoException when the Management API request fails
     */
    public List<String> businessIds(String userId) {
        return groups(userId).stream()
            .filter(Group::member)
            .map(Group::businessId)
            .filter(businessId -> !businessId.isBlank())
            .toList();
    }

    private List<Group> groups(String userId) {
        try {
            return cache.getUnchecked(userId);
        } catch (RuntimeException e) {
            throw new VacoException("Failed to read the group membership of user " + userId, e);
        }
    }

    private List<Group> fetch(String userId) {
        JsonNode memberships = webClient.executeRequest(
                HttpMethod.GET,
                serverUri + "/api/rest/v1/user/" + userId + "/groupmembership",
                Map.of("Authorization", authorization, "Content-Type", "application/json"),
                requestTimeout)
            .orElseThrow(() -> new VacoException("Management API returned no group membership"));
        if (!memberships.isArray()) {
            throw new VacoException("Management API did not return a list of group memberships");
        }
        List<Group> groups = new ArrayList<>();
        for (JsonNode membership : memberships) {
            groups.add(new Group(
                membership.path("id").asString(),
                membership.path("member").asBoolean(false),
                membership.path("customFields").path("businessId").asString("")));
        }
        return List.copyOf(groups);
    }

    private record Group(String id, boolean member, String businessId) {}
}
