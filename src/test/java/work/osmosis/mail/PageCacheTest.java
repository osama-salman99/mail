package work.osmosis.mail;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import eu.osmosis.auth.core.SsoCookie;
import jakarta.servlet.http.Cookie;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import work.osmosis.mail.gmail.GoogleAuth;

/**
 * The page may be kept in the browser's back/forward cache (private, no-cache: still checked with the server,
 * and kept by the phone only), and the sign-in's redirect is never kept, so coming back from Gmail shows the page where it was left. Its stylesheets are kept by the phone only when
 * asked for with the release in the address; without it, and the API, keep no-store.
 */
class PageCacheTest extends WithFakeAuth {

    @Autowired private MockMvc mvc;
    @Autowired private GoogleAuth google;

    @Test
    void thePageMayBeRestoredItsReleasedFilesKeptAndTheApiNeverStored() throws Exception {
        google.rememberAccount(Wall.ACCOUNT);
        AUTH.grant("reader", "mail:view");
        Cookie reader = new Cookie(SsoCookie.NAME, TestCookies.v2(KEY, "reader", TestCookies.inAnHour()));
        for (String page : new String[] {"/", "/index.html"}) {
            mvc.perform(get(page).cookie(reader).accept(MediaType.TEXT_HTML, MediaType.ALL))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "private, no-cache"));
        }
        // With the release in the address, the page's stylesheets are kept by the phone (never by Cloudflare).
        for (String file : new String[] {"/app.css?v=v9", "/brand.css?v=v9", "/favicon.svg?v=v9", "/favicon.png?v=v9"}) {
            mvc.perform(get(file).cookie(reader).accept(MediaType.ALL))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "private, max-age=31536000, immutable"));
        }
        // The page asks for them that way.
        mvc.perform(get("/index.html").cookie(reader).accept(MediaType.TEXT_HTML))
                .andExpect(content().string(Matchers.containsString("/app.css?v=")))
                .andExpect(content().string(Matchers.containsString("/brand.css?v=")))
                .andExpect(content().string(Matchers.containsString("/favicon.svg?v=")))
                .andExpect(content().string(Matchers.containsString("/favicon.png?v=")));
        for (String file : new String[] {"/app.css", "/brand.css", "/app.css?v="}) {
            mvc.perform(get(file).cookie(reader).accept(MediaType.ALL))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")));
        }
        for (String api : new String[] {"/api/state", "/api/state?v=v9"}) {
            mvc.perform(get(api).cookie(reader).accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")));
        }
    }

    /** The sign-in's redirect is for a signed-out visitor: never kept by anyone, or a phone could open it again. */
    @Test
    void theSignInRedirectIsNeverStored() throws Exception {
        google.rememberAccount(Wall.ACCOUNT);
        for (String page : new String[] {"/", "/index.html"}) {
            mvc.perform(get(page).accept(MediaType.TEXT_HTML, MediaType.ALL))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")));
        }
    }
}
