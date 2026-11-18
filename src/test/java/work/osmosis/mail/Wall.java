package work.osmosis.mail;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** What the wall tests share: the page's CSRF token, and every kind of change the page can make. */
final class Wall {

    private Wall() {}

    /** The test owner's Gmail address; a guest must never see it. */
    static final String ACCOUNT = "owner@example.test";

    /** Where Gmail's lasting sign-in is kept. Disconnecting writes it (empty), so it must still be absent. */
    static final String REFRESH_TOKEN = "google.refresh-token";

    /** The token the page fetches before it changes anything, with the session it belongs to. */
    record Csrf(MockHttpSession session, String header, String token) {
        MockHttpServletRequestBuilder on(MockHttpServletRequestBuilder request) {
            return request.session(session).header(header, token);
        }
    }

    static Csrf csrf(MockMvc mvc, Cookie cookie) throws Exception {
        MvcResult r = mvc.perform(get("/api/csrf").cookie(cookie).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andReturn();
        String body = r.getResponse().getContentAsString();
        return new Csrf((MockHttpSession) r.getRequest().getSession(false),
                JsonPath.read(body, "$.headerName"), JsonPath.read(body, "$.token"));
    }

    /**
     * Every change the page can make. None of them reaches Gmail or a push service in these tests: Gmail is not
     * connected, filter 999 does not exist, and the subscription is not a phone's.
     */
    static List<MockHttpServletRequestBuilder> changes() {
        return List.of(
                post("/api/filters/999/undo"),
                post("/api/filters/999/decide-again"),
                post("/api/filters/999/move").contentType(MediaType.APPLICATION_JSON).content("{\"labelId\":\"Label_1\"}"),
                post("/api/emails/not-an-email/move").contentType(MediaType.APPLICATION_JSON).content("{\"labelId\":\"Label_1\"}"),
                post("/api/check"),
                post("/api/relearn"),
                post("/api/disconnect"),
                put("/api/push/subscription").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"endpoint\":\"https://example.test/not-a-phone\"}"));
    }

    /** Connecting Gmail: plain browser visits, so no token. The callback here only reports Google's refusal. */
    static final List<String> CONNECTING = List.of("/oauth/start", "/oauth/callback?error=access_denied");
}
