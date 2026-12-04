package fi.digitraffic.tis.vaco.me;

import fi.digitraffic.tis.SpringBootIntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class MeControllerTests extends SpringBootIntegrationTestBase {

    @Test
    void trivoreUserWithoutGroupLookupGetsRolesAndNoCompanies() throws Exception {
        Jwt jwt = new Jwt("ignored", Instant.now(), Instant.now().plus(1, ChronoUnit.DAYS),
            Map.of("alg", "RS256"), Map.of("sub", "5f1e2d3c4b5a69788796a5b4", "aud", List.of("4825901912012767")));
        SecurityContextHolder.getContext().setAuthentication(
            new JwtAuthenticationToken(jwt, AuthorityUtils.createAuthorityList("vaco.admin", "vaco.apiuser", "FACTOR_BEARER")));

        apiCall(get("/me"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.roles", containsInAnyOrder("vaco.admin", "vaco.apiuser")))
            .andExpect(jsonPath("$.data.companies", empty()));
    }
}
