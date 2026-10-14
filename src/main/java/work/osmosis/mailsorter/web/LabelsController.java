package work.osmosis.mailsorter.web;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import work.osmosis.mailsorter.domain.MadeFilter;
import work.osmosis.mailsorter.domain.MadeFilterRepository;
import work.osmosis.mailsorter.gmail.GmailClient;
import work.osmosis.mailsorter.gmail.GoogleAuth;

/** The Labels tab: every label and the rules that file mail under it, read from Gmail as it is now. */
@RestController
public class LabelsController {

    /** Two Gmail calls per read; a page left open on the tab asks once a minute. */
    private static final Duration KEEP = Duration.ofSeconds(30);

    private final GmailClient gmail;
    private final GoogleAuth auth;
    private final MadeFilterRepository made;
    private List<LabelRules.LabelView> last;
    private Instant readAt = Instant.EPOCH;

    public LabelsController(GmailClient gmail, GoogleAuth auth, MadeFilterRepository made) {
        this.gmail = gmail;
        this.auth = auth;
        this.made = made;
    }

    @GetMapping("/api/labels")
    public synchronized Map<String, Object> labels() throws Exception {
        if (!auth.isConnected()) {
            return Map.of("labels", List.of());
        }
        if (last == null || readAt.isBefore(Instant.now().minus(KEEP))) {
            Set<String> mine = made.findByUndoneAtIsNull().stream().map(MadeFilter::getGmailFilterId)
                    .filter(id -> id != null).collect(Collectors.toSet());
            last = LabelRules.build(gmail.labels(), gmail.rawFilters(), mine);
            readAt = Instant.now();
        }
        return Map.of("labels", last);
    }
}
