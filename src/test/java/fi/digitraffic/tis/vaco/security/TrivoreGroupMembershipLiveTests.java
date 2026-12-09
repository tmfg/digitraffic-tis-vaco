package fi.digitraffic.tis.vaco.security;

import fi.digitraffic.tis.vaco.webhooks.SpringWebClientShim;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.emptyOrNullString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;

/**
 * Calls the real Trivore ID Management API. It runs only when the system property
 * {@code vaco.trivore.live-member-sub} names a user, so CI skips it. The connection settings come from the
 * {@code .env} file in the project directory.
 */
@EnabledIfSystemProperty(named = "vaco.trivore.live-member-sub", matches = ".+")
class TrivoreGroupMembershipLiveTests {

    private static final String ADMIN_GROUP = "6af4519f342b56fa1a9512d1";

    @Test
    void theGivenUserIsAMemberOfTheAdminGroup() throws IOException {
        Properties env = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(".env"))) {
            env.load(reader);
        }
        String serverUri = env.getProperty("vaco.trivoreid.server-uri");
        String clientId = env.getProperty("vaco.trivoreid.client-id");
        String clientSecret = env.getProperty("vaco.trivoreid.client-secret");
        assertThat("server-uri in .env", serverUri, not(emptyOrNullString()));
        assertThat("client-id in .env", clientId, not(emptyOrNullString()));
        assertThat("client-secret in .env", clientSecret, not(emptyOrNullString()));

        TrivoreGroupMembership membership = new TrivoreGroupMembership(
            new SpringWebClientShim(WebClient.create()), serverUri, clientId, clientSecret);

        assertThat(membership.isMember(System.getProperty("vaco.trivore.live-member-sub"), ADMIN_GROUP), equalTo(true));
    }
}
