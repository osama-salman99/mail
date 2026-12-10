package work.osmosis.mail.web;

import eu.osmosis.auth.core.PublicEndpoint;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

/**
 * The privacy page Google's consent screen links to, open without signing in. It names the site it runs on,
 * taken from the domain setting ({@code osmosis.auth.domain}, else {@code BASE_DOMAIN}), so no one's site is
 * written into the page itself.
 */
@RestController
class PrivacyPage {

    private final String html;

    PrivacyPage(@Value("${osmosis.auth.domain:${BASE_DOMAIN:}}") String domain) throws IOException {
        try (InputStream in = new ClassPathResource("privacy.html").getInputStream()) {
            html = new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("@SITE@", HtmlUtils.htmlEscape(domain.strip()));
        }
    }

    @PublicEndpoint
    @GetMapping("/privacy.html")
    ResponseEntity<String> page() {
        return ResponseEntity.ok().contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8)).body(html);
    }
}
