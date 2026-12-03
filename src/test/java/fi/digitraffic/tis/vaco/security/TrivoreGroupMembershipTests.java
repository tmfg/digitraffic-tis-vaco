package fi.digitraffic.tis.vaco.security;

import com.google.common.base.Ticker;
import fi.digitraffic.tis.vaco.VacoException;
import fi.digitraffic.tis.vaco.webhooks.SpringWebClientShim;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpMethod;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

@ExtendWith(MockitoExtension.class)
class TrivoreGroupMembershipTests {

    private static final String SERVER = "https://management.example";
    private static final String USER = "5f1e2d3c4b5a69788796a5b4";
    private static final String GROUP = "6af4519f342b56fa1a9512d1";
    private static final String URL = SERVER + "/api/rest/v1/user/" + USER + "/groupmembership";
    private static final String FINTRAFFIC_BUSINESS_ID = "2942108-7";
    private static final String FINTRAFFIC_CUSTOM_FIELDS = "{\"businessId\":\"" + FINTRAFFIC_BUSINESS_ID + "\"}";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AtomicLong nanos = new AtomicLong();

    @Mock
    private SpringWebClientShim webClient;

    private TrivoreGroupMembership membership;

    @BeforeEach
    void setUp() {
        Ticker ticker = new Ticker() {
            @Override
            public long read() {
                return nanos.get();
            }
        };
        membership = new TrivoreGroupMembership(webClient, SERVER, "client", "secret", ticker);
    }

    private void answer(String json) {
        given(webClient.executeRequest(eq(HttpMethod.GET), eq(URL), any(Map.class), any(Duration.class)))
            .willReturn(Optional.of(read(json)));
    }

    private JsonNode read(String json) {
        return objectMapper.readTree(json);
    }

    /** One item as Trivore ID sends it. */
    private static String item(String id, boolean member) {
        return "{\"id\":\"" + id + "\",\"name\":\"Group " + id + "\",\"description\":\"A group\","
            + "\"member\":" + member + ",\"customFields\":{},\"additionalProperties\":{}}";
    }

    private static String list(String... items) {
        return "[" + String.join(",", items) + "]";
    }

    @Test
    void sendsTheRequestWithBasicAuthentication() {
        answer(list(item(GROUP, true)));

        membership.isMember(USER, GROUP);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> headers = ArgumentCaptor.forClass(Map.class);
        verify(webClient).executeRequest(eq(HttpMethod.GET), eq(URL), headers.capture(), any(Duration.class));
        String expected = "Basic " + Base64.getEncoder().encodeToString("client:secret".getBytes(StandardCharsets.UTF_8));
        assertThat(headers.getValue().get("Authorization"), equalTo(expected));
    }

    @Test
    void memberTrueIsAMember() {
        answer(list(item("other", true), item(GROUP, true)));

        assertThat(membership.isMember(USER, GROUP), equalTo(true));
    }

    @Test
    void anAnswerThatIsNotAListThrowsAndIsNotCached() {
        answer("{\"resources\":[" + item(GROUP, true) + "]}");

        assertThrows(VacoException.class, () -> membership.isMember(USER, GROUP));
        assertThrows(VacoException.class, () -> membership.isMember(USER, GROUP));
        verify(webClient, times(2)).executeRequest(eq(HttpMethod.GET), eq(URL), any(Map.class), any(Duration.class));
    }

    @Test
    void memberFalseIsNotAMember() {
        answer(list(item(GROUP, false)));

        assertThat(membership.isMember(USER, GROUP), equalTo(false));
    }

    @Test
    void absentGroupIsNotAMember() {
        answer(list(item("other", true)));

        assertThat(membership.isMember(USER, GROUP), equalTo(false));
    }

    @Test
    void bothAnswersAreCachedForFiveMinutes() {
        answer(list(item(GROUP, true)));

        assertThat(membership.isMember(USER, GROUP), equalTo(true));
        assertThat(membership.isMember(USER, GROUP), equalTo(true));
        assertThat(membership.isMember(USER, "other-group"), equalTo(false));
        assertThat(membership.isMember(USER, "other-group"), equalTo(false));
        // one request for the user, because the answer lists every group of the user and the user is the cache key
        verify(webClient, times(1)).executeRequest(eq(HttpMethod.GET), eq(URL), any(Map.class), any(Duration.class));

        nanos.addAndGet(Duration.ofMinutes(5).plusSeconds(1).toNanos());
        membership.isMember(USER, GROUP);
        verify(webClient, times(2)).executeRequest(eq(HttpMethod.GET), eq(URL), any(Map.class), any(Duration.class));
        verifyNoMoreInteractions(webClient);
    }

    private static String itemWithCustomFields(String id, boolean member, String customFields) {
        return "{\"id\":\"" + id + "\",\"name\":\"Group " + id + "\",\"member\":" + member
            + ",\"customFields\":" + customFields + "}";
    }

    @Test
    void businessIdsAreTheBusinessIdsOfTheMemberGroups() {
        answer(list(
            itemWithCustomFields("a", true, FINTRAFFIC_CUSTOM_FIELDS),
            itemWithCustomFields("b", true, "{\"businessId\":\"2905040-7\"}"),
            itemWithCustomFields("c", false, "{\"businessId\":\"1111111-1\"}"),
            "{\"id\":\"d\",\"member\":true}",
            itemWithCustomFields("e", true, "{}"),
            itemWithCustomFields("f", true, "{\"businessId\":\"  \"}")));

        assertThat(membership.businessIds(USER), equalTo(List.of(FINTRAFFIC_BUSINESS_ID, "2905040-7")));
    }

    @Test
    void businessIdsIsEmptyWithoutGroups() {
        answer(list());

        assertThat(membership.businessIds(USER), equalTo(List.of()));
    }

    @Test
    void isMemberAndBusinessIdsShareOneRequest() {
        answer(list(itemWithCustomFields(GROUP, true, FINTRAFFIC_CUSTOM_FIELDS)));

        assertThat(membership.isMember(USER, GROUP), equalTo(true));
        assertThat(membership.isMember(USER, "other-group"), equalTo(false));
        assertThat(membership.businessIds(USER), equalTo(List.of(FINTRAFFIC_BUSINESS_ID)));
        verify(webClient, times(1)).executeRequest(eq(HttpMethod.GET), eq(URL), any(Map.class), any(Duration.class));
    }

    @Test
    void businessIdsThrowsOnAFailedRequestAndAsksAgain() {
        given(webClient.executeRequest(eq(HttpMethod.GET), eq(URL), any(Map.class), any(Duration.class)))
            .willReturn(Optional.empty())
            .willReturn(Optional.of(read(list(itemWithCustomFields(GROUP, true, FINTRAFFIC_CUSTOM_FIELDS)))));

        assertThrows(VacoException.class, () -> membership.businessIds(USER));
        assertThat(membership.businessIds(USER), equalTo(List.of(FINTRAFFIC_BUSINESS_ID)));
        verify(webClient, times(2)).executeRequest(eq(HttpMethod.GET), eq(URL), any(Map.class), any(Duration.class));
    }

    @Test
    void aFailureThrowsAndIsNotCached() {
        given(webClient.executeRequest(eq(HttpMethod.GET), eq(URL), any(Map.class), any(Duration.class)))
            .willReturn(Optional.empty())
            .willReturn(Optional.of(read(list(item(GROUP, true)))));

        assertThrows(VacoException.class, () -> membership.isMember(USER, GROUP));
        assertThat(membership.isMember(USER, GROUP), equalTo(true));
        verify(webClient, times(2)).executeRequest(eq(HttpMethod.GET), eq(URL), any(Map.class), any(Duration.class));
    }

    @Test
    void aTransportErrorThrows() {
        given(webClient.executeRequest(eq(HttpMethod.GET), eq(URL), any(Map.class), any(Duration.class)))
            .willThrow(new IllegalStateException("HTTP 500"));

        assertThrows(VacoException.class, () -> membership.isMember(USER, GROUP));
    }

    @Test
    void aRequestThatNeverAnswersFailsWithinTheTimeout() {
        WebClient silent = WebClient.builder()
            .exchangeFunction(request -> Mono.never())
            .build();
        TrivoreGroupMembership slow = new TrivoreGroupMembership(
            new SpringWebClientShim(silent), SERVER, "client", "secret", Ticker.systemTicker(),
            Duration.ofMillis(200));

        assertTimeoutPreemptively(Duration.ofSeconds(5),
            () -> assertThrows(VacoException.class, () -> slow.isMember(USER, GROUP)));
    }
}
