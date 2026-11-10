package work.osmosis.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import eu.osmosis.auth.core.SsoCookie;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import work.osmosis.mail.domain.SettingRepository;
import work.osmosis.mail.gmail.GoogleAuth;

/**
 * Signed-in people who are not the owner. A guest of the flat (only {@code home-control:lights}) gets the
 * "no access" page or {@code {"error":"no access"}}, never the login and never a word of the owner's mail.
 * Someone with {@code mail:view} reads everything and changes nothing; {@code mail:edit} is what changes things.
 * Each test uses its own name, because the app remembers osmosis-auth's answer for 15 seconds.
 */
@SpringBootTest(properties = {"SSO_SIGNING_KEY=" + GuestAccessTest.KEY, "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:mail-guest-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "mail.missed.ntfy-url=http://127.0.0.1:1/ntfy"})
@AutoConfigureMockMvc
class GuestAccessTest {

    static final String KEY = "guest-test-key";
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
    @Autowired private SettingRepository settings;

    @BeforeEach
    void anAccount() {
        google.rememberAccount(Wall.ACCOUNT);
    }

    private static Cookie user(String name) {
        return new Cookie(SsoCookie.NAME, TestCookies.v2(KEY, name, TestCookies.inAnHour()));
    }

    @Test
    void aGuestOfTheFlatGetsNoAccessNeverTheLoginAndNoMail() throws Exception {
        AUTH.grant("guest", "home-control:lights");
        AUTH.grant("guest-friend", "mail:view");
        // What a browser sends when someone opens the address: HTML first, anything else after.
        for (String page : new String[] {"/", "/index.html", Wall.CONNECTING.get(0), Wall.CONNECTING.get(1)}) {
            String html = mvc.perform(get(page).cookie(user("guest")).accept(MediaType.TEXT_HTML, MediaType.ALL))
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist("Location"))
                    .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                    .andReturn().getResponse().getContentAsString();
            assertThat(html).as(page).contains("<h1>Mail</h1>", "Ask the owner for access.", "Sign out")
                    .doesNotContain(Wall.ACCOUNT);
        }
        for (String read : new String[] {"/api/state", "/api/labels", "/api/push/key", "/api/csrf", "/osmosis/me"}) {
            mvc.perform(get(read).cookie(user("guest")).accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist("Location"))
                    .andExpect(content().json("{\"error\":\"no access\"}", JsonCompareMode.STRICT));
        }
        // Without the page's token a change stops at the CSRF check, still with no way to the login.
        mvc.perform(post("/api/check").cookie(user("guest")).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Location"));
        // With a token borrowed from someone allowed to load the page, the privilege check is what stops it.
        Wall.Csrf borrowed = Wall.csrf(mvc, user("guest-friend"));
        for (MockHttpServletRequestBuilder change : Wall.changes()) {
            mvc.perform(borrowed.on(change).cookie(user("guest")).accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist("Location"))
                    .andExpect(content().json("{\"error\":\"no access\"}", JsonCompareMode.STRICT));
        }
        assertThat(settings.findById(Wall.REFRESH_TOKEN)).as("Gmail was never disconnected").isEmpty();
        assertThat(AUTH.hits("guest")).as("the guest's privileges were really asked for").isPositive();
    }

    @Test
    void someoneWhoCanViewReadsEverythingButChangesNothing() throws Exception {
        AUTH.grant("viewer", "mail:view");
        mvc.perform(get("/").cookie(user("viewer")).accept(MediaType.TEXT_HTML, MediaType.ALL))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("index.html"));
        mvc.perform(get("/api/state").cookie(user("viewer")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.account").value(Wall.ACCOUNT));
        mvc.perform(get("/api/labels").cookie(user("viewer"))).andExpect(status().isOk());
        mvc.perform(get("/api/push/key").cookie(user("viewer")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.key").isNotEmpty());
        mvc.perform(get("/osmosis/me").cookie(user("viewer")).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"user\":\"viewer\",\"owner\":false,\"privileges\":[\"mail:view\"]}",
                        JsonCompareMode.STRICT));
        Wall.Csrf own = Wall.csrf(mvc, user("viewer"));
        for (MockHttpServletRequestBuilder change : Wall.changes()) {
            mvc.perform(own.on(change).cookie(user("viewer")).accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist("Location"))
                    .andExpect(content().json("{\"error\":\"forbidden\"}", JsonCompareMode.STRICT));
        }
        for (String connect : Wall.CONNECTING) {
            mvc.perform(get(connect).cookie(user("viewer")).accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist("Location"))
                    .andExpect(content().json("{\"error\":\"forbidden\"}", JsonCompareMode.STRICT));
        }
        assertThat(settings.findById(Wall.REFRESH_TOKEN)).as("Gmail was never disconnected").isEmpty();
    }

    @Test
    void someoneWhoCanEditChangesThings() throws Exception {
        AUTH.grant("editor", "mail:view", "mail:edit");
        Wall.Csrf own = Wall.csrf(mvc, user("editor"));
        mvc.perform(own.on(post("/api/check")).cookie(user("editor")))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"started\":true}", JsonCompareMode.STRICT));
        // No Google client in this test, so connecting says so on the page instead of going to Google.
        mvc.perform(get("/oauth/start").cookie(user("editor")))
                .andExpect(status().isFound())
                .andExpect(result -> assertThat(result.getResponse().getHeader("Location")).startsWith("/?problem="));
    }

    @Test
    void aSignedOutVisitorIsSentToTheLoginAsBefore() throws Exception {
        for (String path : new String[] {"/", "/index.html", "/api/state", "/api/labels", "/api/push/key", "/api/csrf",
                "/oauth/start", "/oauth/callback?code=x&state=y"}) {
            mvc.perform(get(path).accept(MediaType.TEXT_HTML, MediaType.ALL))
                    .andExpect(status().isFound())
                    .andExpect(result -> assertThat(result.getResponse().getHeader("Location")).as(path)
                            .startsWith("https://auth.example.test/"));
        }
    }
}
