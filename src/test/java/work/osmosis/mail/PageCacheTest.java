package work.osmosis.mail;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import eu.osmosis.auth.core.SsoCookie;
import jakarta.servlet.http.Cookie;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import work.osmosis.mail.gmail.GoogleAuth;

/**
 * The page may be kept in the browser's back/forward cache (no-cache: still checked with the server),
 * so coming back from Gmail shows the page where it was left. The API keeps no-store.
 */
@SpringBootTest(properties = {"SSO_SIGNING_KEY=" + PageCacheTest.KEY, "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:mail-cache-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "mail.missed.ntfy-url=http://127.0.0.1:1/ntfy"})
@AutoConfigureMockMvc
class PageCacheTest {

    static final String KEY = "cache-test-key";
    static final FakeAuthServer AUTH = FakeAuthServer.start();

    @DynamicPropertySource
    static void lookup(DynamicPropertyRegistry registry) {
        registry.add("osmosis.auth.lookup-url", AUTH::url);
    }

    @AfterAll
    static void stop() {
        AUTH.close();
    }

    @Autowired private MockMvc mvc;
    @Autowired private GoogleAuth google;

    @Test
    void thePageMayBeRestoredButTheApiIsNeverStored() throws Exception {
        google.rememberAccount(Wall.ACCOUNT);
        AUTH.grant("reader", "mail:view");
        Cookie reader = new Cookie(SsoCookie.NAME, TestCookies.v2(KEY, "reader", TestCookies.inAnHour()));
        for (String page : new String[] {"/", "/index.html"}) {
            mvc.perform(get(page).cookie(reader).accept(MediaType.TEXT_HTML, MediaType.ALL))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-cache"));
        }
        mvc.perform(get("/api/state").cookie(reader).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")));
    }
}
