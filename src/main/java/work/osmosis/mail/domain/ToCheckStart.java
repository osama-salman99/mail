package work.osmosis.mail.domain;

import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Once, when "To check" first arrives: mail Mail labelled alone more than three days before counts as looked at,
 * so the list starts with what is recent (what the old "missed" figure counted) rather than every email ever.
 */
@Component
public class ToCheckStart {

    private static final Logger log = LoggerFactory.getLogger(ToCheckStart.class);
    static final String DONE = "to-check-started";

    private final SeenMessageRepository seen;
    private final SettingRepository settings;

    public ToCheckStart(SeenMessageRepository seen, SettingRepository settings) {
        this.seen = seen;
        this.settings = settings;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (settings.read(DONE).isPresent()) {
            return;
        }
        Instant now = Instant.now();
        int n = seen.markCheckedBefore(now.minus(Duration.ofDays(3)));
        settings.write(DONE, now.toString());
        log.info("To check starts with the last three days: {} older emails count as looked at", n);
    }
}
