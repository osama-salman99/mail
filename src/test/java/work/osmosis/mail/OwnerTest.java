package work.osmosis.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import eu.osmosis.auth.core.SsoCookie;
import jakarta.servlet.http.Cookie;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import work.osmosis.mail.gmail.GoogleAuth;

/**
 * The owner, as osmosis-auth vouches for the cookie (the contract's own test vector), opens everything, every
 * change included. A cookie that only claims to be the owner's, signed with any other key, is sent to sign in:
 * the app holds no key of its own and trusts only osmosis-auth's answer.
 */
class OwnerTest extends AsTheOwner {

    @Autowired private MockMvc mvc;
    @Autowired private GoogleAuth google;

    private final Cookie owner = new Cookie(SsoCookie.NAME, OWNER_VECTOR);

    @BeforeEach
    void anAccount() {
        google.rememberAccount(Wall.ACCOUNT);
    }

    @Test
    void theOwnerReadsEverything() throws Exception {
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
    void theOwnerCanChangeEverything() throws Exception {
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

    @Test
    void aCookieSignedWithAnyOtherKeyIsSentToSignIn() throws Exception {
        Cookie forged = new Cookie(SsoCookie.NAME, TestCookies.v1("a-guessed-key", "owner", TestCookies.inAnHour()));
        mvc.perform(get("/api/state").cookie(forged).accept(MediaType.TEXT_HTML))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", org.hamcrest.Matchers.startsWith("https://auth.example.test/")));
        mvc.perform(get("/osmosis/me").cookie(forged).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().is3xxRedirection());
    }
}
