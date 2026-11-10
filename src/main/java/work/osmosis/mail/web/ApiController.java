package work.osmosis.mail.web;

import eu.osmosis.auth.core.RequiresPrivilege;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import work.osmosis.mail.domain.MadeFilter;
import work.osmosis.mail.domain.MadeFilterRepository;
import work.osmosis.mail.domain.SeenMessage;
import work.osmosis.mail.domain.SeenMessageRepository;
import work.osmosis.mail.gmail.GmailClient;
import work.osmosis.mail.gmail.GoogleAuth;
import work.osmosis.mail.sort.Classifier;
import work.osmosis.mail.sort.Model;
import work.osmosis.mail.sort.Sorter;

/** What the page reads, and what it can ask for: undo, decide again, check now, relearn, disconnect. */
@RestController
@RequiresPrivilege(ApiController.VIEW)
public class ApiController {

    /** Reading what the service did: the account, the filters it made, the mail it left or missed, the labels. */
    static final String VIEW = "mail:view";
    /** Anything that changes Gmail or the service: undo, decide again, check, relearn, connect, disconnect, notices. */
    static final String EDIT = "mail:edit";
    /** The page itself: any privilege of this app. */
    static final String PAGE = "mail:*";

    private final GoogleAuth auth;
    private final Sorter sorter;
    private final MadeFilterRepository made;
    private final SeenMessageRepository seen;

    public ApiController(GoogleAuth auth, Sorter sorter, MadeFilterRepository made, SeenMessageRepository seen) {
        this.auth = auth;
        this.sorter = sorter;
        this.made = made;
        this.seen = seen;
    }

    @GetMapping("/api/state")
    public Map<String, Object> state() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("configured", auth.isConfigured());
        out.put("connected", auth.isConnected());
        out.put("account", auth.account().orElse(null));
        out.put("activity", sorter.activity());
        out.put("lastCheck", sorter.lastCheck());
        out.put("problem", sorter.lastProblem());
        Model model = sorter.model();
        if (model != null) {
            out.put("labels", model.labelNames().size());
            out.put("samples", model.samples());
            out.put("learnedAt", model.builtAt());
        }
        out.put("filters", made.findTop200ByOrderByCreatedAtDesc().stream().map(this::filter).toList());
        out.put("left", seen.findTop100ByOutcomeOrderBySeenAtDesc("LEFT").stream().map(ApiController::left).toList());
        out.put("missed", seen.findTop100ByGapReasonIsNotNullOrderBySeenAtDesc().stream().map(ApiController::missed).toList());
        return out;
    }

    @RequiresPrivilege(EDIT)
    @PostMapping("/api/filters/{id}/undo")
    public ResponseEntity<?> undo(@PathVariable long id) throws Exception {
        if (!made.existsById(id)) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(filter(sorter.undo(id)));
    }

    @RequiresPrivilege(EDIT)
    @PostMapping("/api/filters/{id}/decide-again")
    public ResponseEntity<?> decideAgain(@PathVariable long id) throws Exception {
        if (!made.existsById(id)) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(filter(sorter.undo(id, true)));
    }

    @RequiresPrivilege(EDIT)
    @PostMapping("/api/check")
    public Map<String, Object> check() {
        sorter.runSoon(false);
        return Map.of("started", true);
    }

    @RequiresPrivilege(EDIT)
    @PostMapping("/api/relearn")
    public Map<String, Object> relearn() {
        sorter.runSoon(true);
        return Map.of("started", true);
    }

    @RequiresPrivilege(EDIT)
    @PostMapping("/api/disconnect")
    public Map<String, Object> disconnect() {
        auth.disconnect();
        return Map.of("connected", false);
    }

    /**
     * The token the page needs before it may change anything; see orders-app for why it is fetched. Part of the
     * page, not a read: someone who may only look still loads it, then gets a 403 on a change.
     */
    @RequiresPrivilege(PAGE)
    @GetMapping("/api/csrf")
    public Map<String, String> csrf(CsrfToken token) {
        return Map.of("headerName", token.getHeaderName(), "token", token.getToken());
    }

    private Map<String, Object> filter(MadeFilter f) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", f.getId());
        // As the label is in Gmail now: renamed or recoloured since, it shows as it is.
        GmailClient.Label label = sorter.label(f.getLabelId());
        out.put("label", label != null ? label.name() : f.getLabelName());
        out.put("labelBackground", label != null ? label.background() : null);
        out.put("labelText", label != null ? label.text() : null);
        // As chips: the senders, then whether job mail is kept out or which words must appear.
        String query = f.getCriteriaQuery();
        out.put("fromValues", LabelRules.alternatives(f.getCriteriaFrom() == null ? "" : f.getCriteriaFrom()));
        out.put("notJobs", Classifier.NOT_JOB_MAIL.equals(query));
        out.put("words", query == null || Classifier.NOT_JOB_MAIL.equals(query) ? null : query);
        out.put("scope", f.getScope());
        out.put("reason", f.getReason());
        out.put("method", f.getMethod());
        out.put("triggerFrom", f.getTriggerFrom());
        out.put("triggerSubject", f.getTriggerSubject());
        out.put("createdAt", f.getCreatedAt());
        out.put("changed", f.getChangedCount());
        out.put("archives", f.getRemoveLabelIds() != null && f.getRemoveLabelIds().contains("INBOX"));
        out.put("forwardTo", f.getForwardTo());
        out.put("undoneAt", f.getUndoneAt());
        out.put("decideAgain", f.isDecideAgain());
        out.put("newLabel", f.getCreatedLabelId() != null);
        return out;
    }

    private static Map<String, Object> left(SeenMessage m) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", m.getFromHeader());
        out.put("subject", m.getSubject());
        out.put("seenAt", m.getSeenAt());
        out.put("why", m.getNote());
        out.put("closest", m.getGuessLabel());
        return out;
    }

    /** An email no rule could place: why, and the label Claude gave it alone (null when none). */
    private static Map<String, Object> missed(SeenMessage m) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", m.getFromHeader());
        out.put("subject", m.getSubject());
        out.put("seenAt", m.getSeenAt());
        out.put("why", m.getGapReason());
        out.put("labelled", "LABELLED".equals(m.getOutcome()) ? m.getGuessLabel() : null);
        return out;
    }
}
