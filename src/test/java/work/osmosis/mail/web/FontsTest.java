package work.osmosis.mail.web;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import eu.osmosis.auth.core.SsoCookie;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** The page loads its font from here, never from Google, and the font file may be kept for a year. */
/* The same settings as OwnerWithoutOsmosisAuthTest, so the tests share one started app. */
@SpringBootTest(properties = {"SSO_SIGNING_KEY=test-signing-key-0123456789", "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:mail-owner-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "osmosis.auth.lookup-url=http://127.0.0.1:1/api/me",
        "mail.google.client-id=test-client-id", "mail.google.client-secret=test-client-not-secret",
        "mail.missed.ntfy-url=http://127.0.0.1:1/ntfy"})
@AutoConfigureMockMvc
class FontsTest {

    @Autowired
    MockMvc mvc;

    @Test
    void thePageAsksNoOneElseForItsFont() throws Exception {
        mvc.perform(get("/privacy.html").accept(MediaType.TEXT_HTML)).andExpect(status().isOk())
                .andExpect(content().string(not(containsString("fonts.googleapis.com"))))
                .andExpect(content().string(containsString("/fonts/manrope-v23-latin.woff2")));
    }

    /** Fetched signed out, like the page itself, and kept by the phone for a year. */
    @Test
    void theFontIsKeptForAYear() throws Exception {
        mvc.perform(get("/fonts/manrope-v23-latin.woff2"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("immutable")));
    }

    @Test
    void theInboxPageAsksNoOneElseForItsFontEither() throws Exception {
        String page = new String(new ClassPathResource("static/index.html").getInputStream().readAllBytes());
        org.junit.jupiter.api.Assertions.assertFalse(page.contains("fonts.googleapis.com"));
        org.junit.jupiter.api.Assertions.assertTrue(page.contains("/fonts/manrope-v23-latin.woff2"));
    }
}
