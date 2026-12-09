package fi.digitraffic.tis.vaco.ui;

import fi.digitraffic.tis.SpringBootIntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestPropertySource(properties = {
    "vaco.ui.auth-provider=trivore",
    "vaco.trivore.issuer-uri=https://id.example/trivore",
    "vaco.trivore.ui-client-id=4825901912012767",
    "vaco.trivore.admin-group-id=6af4519f342b56fa1a9512d1"
})
class UiBootstrapIntegrationTests extends SpringBootIntegrationTestBase {

    @Test
    void bootstrapTellsTheUiWhichProviderToSignInWith() throws Exception {
        apiCall(get("/ui/bootstrap"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.authProvider").value("trivore"))
            .andExpect(jsonPath("$.trivoreAuthority").value("https://id.example/trivore"))
            .andExpect(jsonPath("$.trivoreClientId").value("4825901912012767"));
    }
}
