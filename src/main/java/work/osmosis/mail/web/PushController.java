package work.osmosis.mail.web;

import eu.osmosis.auth.core.RequiresPrivilege;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import work.osmosis.mail.domain.PushSubscription;
import work.osmosis.mail.domain.PushSubscriptionRepository;
import work.osmosis.mail.push.WebPush;

/** The home-screen app signing up for notifications: it fetches the key, the phone subscribes, the page reports back. */
@RestController
@Transactional
public class PushController {

    private final WebPush push;
    private final PushSubscriptionRepository subscriptions;

    public PushController(WebPush push, PushSubscriptionRepository subscriptions) {
        this.push = push;
        this.subscriptions = subscriptions;
    }

    /** The public half of the key, fetched by the home-screen app before it signs up: part of the page, not a read. */
    @RequiresPrivilege(ApiController.PAGE)
    @GetMapping("/api/push/key")
    public Map<String, String> key() {
        return Map.of("key", push.publicKey());
    }

    /**
     * The phone's subscription as the browser gives it ({endpoint, keys: {p256dh, auth}}). Sent on every open, so a
     * phone that iOS quietly signed out comes back by itself. A new one gets a first notification at once.
     *
     * <p>Needs {@code mail:edit}: once any phone has signed up, the notices stop going to ntfy and go to the
     * phones instead, so signing one up changes where the owner's notices land.
     */
    @RequiresPrivilege(ApiController.EDIT)
    @PutMapping("/api/push/subscription")
    public Map<String, Object> subscribe(@RequestBody Map<String, Object> body) {
        String endpoint = String.valueOf(body.get("endpoint"));
        Object keys = body.get("keys");
        if (!WebPush.isPushService(endpoint) || !(keys instanceof Map<?, ?> k)
                || !(k.get("p256dh") instanceof String p256dh) || !(k.get("auth") instanceof String auth)
                || p256dh.length() > 200 || auth.length() > 100 || endpoint.length() > 1000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "That is not a phone's push subscription.");
        }
        boolean fresh = subscriptions.findById(endpoint)
                .map(s -> !s.getP256dh().equals(p256dh) || !s.getAuth().equals(auth)).orElse(true);
        PushSubscription s = subscriptions.save(new PushSubscription(endpoint, p256dh, auth));
        boolean sent = fresh && push.sendTo(s, "Mail", "Notifications are on.", "/", "welcome");
        return Map.of("subscribed", true, "sent", sent);
    }
}
