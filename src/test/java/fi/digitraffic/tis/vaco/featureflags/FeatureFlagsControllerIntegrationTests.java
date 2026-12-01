package fi.digitraffic.tis.vaco.featureflags;

import tools.jackson.core.type.TypeReference;
import fi.digitraffic.tis.SpringBootIntegrationTestBase;
import fi.digitraffic.tis.utilities.Streams;
import fi.digitraffic.tis.vaco.api.model.Resource;
import fi.digitraffic.tis.vaco.featureflags.model.FeatureFlag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class FeatureFlagsControllerIntegrationTests extends SpringBootIntegrationTestBase {
    TypeReference<Resource<List<FeatureFlag>>> listFeatureFlagsType = new TypeReference<>() {};
    TypeReference<Resource<FeatureFlag>> featureFlagType = new TypeReference<>() {};

    @Autowired
    FeatureFlagsService featureFlagsService;

    @Test
    void canListAllFeatureFlags() throws Exception {
        MvcResult response = apiCall(get("/feature-flags"))
            .andExpect(status().isOk())
            .andReturn();
        List<FeatureFlag> featureFlags = apiResponse(response, listFeatureFlagsType).data();

        assertThat(
            Streams.map(featureFlags, FeatureFlag::name).toSet(),
            equalTo(Set.of("emails.entryCompleteEmail", "emails.feedStatusEmail", "scheduledTasks.oldDataCleanup", "tasks.prepareDownload.skipDownloadOnStaleETag")));
    }

    @Test
    void tokenWithoutOidRecordsSubAsTheActor() throws Exception {
        String userId = "5f1e2d3c4b5a69788796a5b4";
        Jwt jwt = new Jwt("ignored", Instant.now(), Instant.now().plus(1, ChronoUnit.DAYS),
            Map.of("alg", "RS256"), Map.of("sub", userId, "aud", List.of("4825901912012767")));
        JwtAuthenticationToken token =
            new JwtAuthenticationToken(jwt, AuthorityUtils.createAuthorityList("vaco.admin", "vaco.apiuser"));

        apiCall(post("/feature-flags/emails.feedStatusEmail/enable").principal(token)).andExpect(status().isOk());

        assertThat(featureFlagsService.findFeatureFlag("emails.feedStatusEmail").get().modifiedBy(), equalTo(userId));
    }

    @Test
    void canEnableAndDisableFlag() throws Exception {
        MvcResult enableResponse = apiCall(post("/feature-flags/emails.feedStatusEmail/enable"))
            .andExpect(status().isOk())
            .andReturn();
        assertThat(apiResponse(enableResponse, featureFlagType).data().enabled(), equalTo(true));
        assertThat(featureFlagsService.isFeatureFlagEnabled("emails.feedStatusEmail"), equalTo(true));

        MvcResult disableResponse = apiCall(post("/feature-flags/emails.feedStatusEmail/disable"))
            .andExpect(status().isOk())
            .andReturn();
        assertThat(apiResponse(disableResponse, featureFlagType).data().enabled(), equalTo(false));
        assertThat(featureFlagsService.isFeatureFlagEnabled("emails.feedStatusEmail"), equalTo(false));

        MvcResult enableAgainResponse = apiCall(post("/feature-flags/emails.feedStatusEmail/enable"))
            .andExpect(status().isOk())
            .andReturn();
        FeatureFlag reEnabled = apiResponse(enableAgainResponse, featureFlagType).data();
        assertThat(reEnabled.enabled(), equalTo(true));
        assertThat(featureFlagsService.isFeatureFlagEnabled("emails.feedStatusEmail"), equalTo(true));

        MvcResult response = apiCall(get("/feature-flags"))
            .andExpect(status().isOk())
            .andReturn();
        List<FeatureFlag> featureFlags = apiResponse(response, listFeatureFlagsType).data();
        Optional<FeatureFlag> feedStatusEmailFlag = Streams.filter(featureFlags, FeatureFlag::enabled).findFirst();

        assertAll(
            () -> assertThat(feedStatusEmailFlag.isPresent(), equalTo(true)),
            () -> assertThat(feedStatusEmailFlag.get(), equalTo(reEnabled))
        );
    }
}
