package work.osmosis.mail.web;

import eu.osmosis.auth.core.RequiresPrivilege;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import work.osmosis.mail.domain.MadeFilter;
import work.osmosis.mail.domain.MadeFilterRepository;
import work.osmosis.mail.gmail.GmailClient;
import work.osmosis.mail.gmail.GoogleAuth;

/** The Labels tab: every label and the rules that file mail under it, read from Gmail as it is now. */
@RestController
@RequiresPrivilege(ApiController.VIEW)
public class LabelsController {

    private static final Logger log = LoggerFactory.getLogger(LabelsController.class);

    /** Reading Gmail takes seconds, so the tab is always served the last copy at once; one older than this is
     *  refreshed in the background, and the page, which asks again every minute, picks the new one up. */
    private static final Duration KEEP = Duration.ofSeconds(30);

    private final GmailClient gmail;
    private final GoogleAuth auth;
    private final MadeFilterRepository made;
    private final ExecutorService refresher = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "labels-refresh");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private volatile List<LabelRules.LabelView> last;
    private volatile Instant readAt = Instant.EPOCH;

    public LabelsController(GmailClient gmail, GoogleAuth auth, MadeFilterRepository made) {
        this.gmail = gmail;
        this.auth = auth;
        this.made = made;
    }

    /** Read at start-up and every five minutes after, so even a visit after a quiet spell finds a recent
     *  copy; edits made straight in Gmail show up within that time. Two Gmail calls each time. */
    @Scheduled(initialDelay = 0, fixedDelay = 300_000)
    public void keepFresh() {
        refreshLater();
    }

    @GetMapping("/api/labels")
    public Map<String, Object> labels() throws Exception {
        if (!auth.isConnected()) {
            return Map.of("labels", List.of());
        }
        if (last == null) {
            synchronized (this) {
                if (last == null) {
                    read();
                }
            }
        } else if (readAt.isBefore(Instant.now().minus(KEEP))) {
            refreshLater();
        }
        return Map.of("labels", last);
    }

    private void refreshLater() {
        if (!refreshing.compareAndSet(false, true)) {
            return;
        }
        refresher.execute(() -> {
            try {
                if (auth.isConnected()) {
                    read();
                }
            } catch (Exception e) {
                log.warn("Could not read labels from Gmail: {}", e.toString());
            } finally {
                refreshing.set(false);
            }
        });
    }

    private void read() throws Exception {
        Set<String> mine = made.findByUndoneAtIsNull().stream().map(MadeFilter::getGmailFilterId)
                .filter(id -> id != null).collect(Collectors.toSet());
        last = LabelRules.build(gmail.labels(), gmail.rawFilters(), mine);
        readAt = Instant.now();
    }
}
