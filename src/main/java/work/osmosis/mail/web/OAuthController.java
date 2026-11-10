package work.osmosis.mail.web;

import eu.osmosis.auth.core.RequiresPrivilege;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import work.osmosis.mail.gmail.GoogleAuth;
import work.osmosis.mail.sort.Sorter;

/**
 * The two ends of connecting Gmail. Both sit behind the SSO wall like everything else: the person
 * pressing "Connect" is signed in, and Google sends that same browser back to the callback.
 *
 * <p>Both need {@code mail:edit}: connecting another account, or none, changes whose mail is sorted.
 */
@Controller
@RequiresPrivilege(ApiController.EDIT)
public class OAuthController {

    private static final Logger log = LoggerFactory.getLogger(OAuthController.class);

    private final GoogleAuth auth;
    private final Sorter sorter;

    public OAuthController(GoogleAuth auth, Sorter sorter) {
        this.auth = auth;
        this.sorter = sorter;
    }

    @GetMapping("/oauth/start")
    public String start() {
        if (!auth.isConfigured()) {
            return problem("The Google client ID and secret are not set on the server yet.");
        }
        return "redirect:" + auth.authorizationUrl();
    }

    @GetMapping("/oauth/callback")
    public String callback(@RequestParam(required = false) String code,
                           @RequestParam(required = false) String state,
                           @RequestParam(required = false) String error) {
        if (error != null) {
            return problem("Google said: " + error);
        }
        try {
            auth.finish(state, code);
        } catch (IllegalStateException e) {
            return problem(e.getMessage());
        } catch (Exception e) {
            log.warn("Finishing the Gmail sign-in failed", e);
            return problem("Signing in to Gmail failed: " + e.getMessage());
        }
        sorter.runSoon(true);
        return "redirect:/";
    }

    private static String problem(String message) {
        return "redirect:/?problem=" + URLEncoder.encode(message, StandardCharsets.UTF_8);
    }
}
