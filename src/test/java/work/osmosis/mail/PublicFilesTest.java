package work.osmosis.mail;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/**
 * What stays open without signing in: the privacy page (Google's consent screen links to it), the notification
 * worker (the browser checks it for updates without the cookie), the manifest, icons and start-up pictures (a
 * phone fetches them when adding the app to the home screen), and the shared files.
 */
/* The same settings as OwnerWithoutOsmosisAuthTest, so the tests share one started app. */
@SpringBootTest(properties = {"SSO_SIGNING_KEY=" + OwnerWithoutOsmosisAuthTest.KEY, "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:mail-owner-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "osmosis.auth.lookup-url=http://127.0.0.1:1/api/me",
        "mail.google.client-id=test-client-id", "mail.google.client-secret=test-client-not-secret",
        "mail.missed.ntfy-url=http://127.0.0.1:1/ntfy"})
@AutoConfigureMockMvc
class PublicFilesTest {

    @Autowired private MockMvc mvc;

    @Test
    void thePublicFilesAnswerWithoutSigningIn() throws Exception {
        for (String path : new String[] {"/privacy.html", "/sw.js", "/favicon.svg", "/manifest.json", "/icon-192.png",
                "/icon-512.png", "/icon-maskable-512.png", "/startup-dark.png", "/version",
                "/app.css", "/brand.css", "/favicon.png", "/apple-touch-icon.png"}) {
            mvc.perform(get(path).accept(MediaType.ALL))
                    .andExpect(status().isOk())
                    .andExpect(header().doesNotExist("Location"));
        }
    }

    @Test
    void thePrivacyPageNamesTheSiteFromTheDomainSetting() throws Exception {
        String page = mvc.perform(get("/privacy.html").accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(page)
                .contains("runs on example.test for the single Gmail account of its owner")
                .contains("stays on the example.test server")
                .doesNotContain("@SITE@").doesNotContain("@OSMOSIS_VERSION@");
    }
}
