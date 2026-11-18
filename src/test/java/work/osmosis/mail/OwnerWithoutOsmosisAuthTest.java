package work.osmosis.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import eu.osmosis.auth.core.SsoCookie;
import jakarta.servlet.http.Cookie;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import work.osmosis.mail.gmail.GoogleAuth;

/**
 * The owner never depends on osmosis-auth: with the privilege lookup pointing at a port that refuses every
 * connection, the owner's cookie (the contract's own test vector) still opens everything, every change included.
 */
@SpringBootTest(properties = {"SSO_SIGNING_KEY=" + OwnerWithoutOsmosisAuthTest.KEY, "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:mail-owner-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "osmosis.auth.lookup-url=http://127.0.0.1:1/api/me",
        "mail.google.client-id=test-client-id", "mail.google.client-secret=test-client-not-secret",
        "mail.missed.ntfy-url=http://127.0.0.1:1/ntfy"})
@AutoConfigureMockMvc
class OwnerWithoutOsmosisAuthTest {

    /** The contract's test key, owner {@code owner}, and its valid v1 cookie (expires in 2100). */
    static final String KEY = "test-signing-key-0123456789";
    static final String OWNER_VECTOR =
            "b3duZXI6NDEwMjQ0NDgwMDo0N2RlODcxNDA1MmFlN2VmMzgxMWQ1M2YwMWQ1ZmRmMWMyNGE1ZDc0MThjZjBmYmEzYWFjMTMyNjg5NjFjNzNh";

    @Autowired private MockMvc mvc;
    @Autowired private GoogleAuth google;

    private final Cookie owner = new Cookie(SsoCookie.NAME, OWNER_VECTOR);

    @BeforeEach
    void anAccount() {
        google.rememberAccount(Wall.ACCOUNT);
    }

    @Test
    void theOwnerReadsEverythingWithOsmosisAuthDown() throws Exception {
        mvc.perform(get("/").cookie(owner).accept(MediaType.TEXT_HTML, MediaType.ALL))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("index.html"));
        String page = mvc.perform(get("/index.html").cookie(owner).accept(MediaType.TEXT_HTML, MediaType.ALL))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(page).contains("/api/state");
        mvc.perform(get("/api/state").cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(true))
                .andExpect(jsonPath("$.account").value(Wall.ACCOUNT));
        mvc.perform(get("/api/labels").cookie(owner))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"labels\":[]}", JsonCompareMode.STRICT));
        mvc.perform(get("/api/push/key").cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.key").isNotEmpty());
        mvc.perform(get("/osmosis/me").cookie(owner).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"user\":\"owner\",\"owner\":true,\"privileges\":[\"*\"]}",
                        JsonCompareMode.STRICT));
    }

    @Test
    void theOwnerCanStillChangeEverythingWithOsmosisAuthDown() throws Exception {
        Wall.Csrf csrf = Wall.csrf(mvc, owner);
        List<MockHttpServletRequestBuilder> changes = Wall.changes();
        // Each answer is the handler's own, so each one ran.
        int[] expected = {404, 404, 404, 404, 200, 200, 200, 400};
        for (int i = 0; i < changes.size(); i++) {
            mvc.perform(csrf.on(changes.get(i)).cookie(owner).accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().is(expected[i]));
        }
        mvc.perform(get("/oauth/start").cookie(owner))
                .andExpect(status().isFound())
                .andExpect(result -> assertThat(result.getResponse().getHeader("Location"))
                        .startsWith("https://accounts.google.com/o/oauth2/v2/auth?"));
        mvc.perform(get("/oauth/callback?error=access_denied").cookie(owner))
                .andExpect(status().isFound())
                .andExpect(result -> assertThat(result.getResponse().getHeader("Location"))
                        .startsWith("/?problem=Google+said"));
    }
}
