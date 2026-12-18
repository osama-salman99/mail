package work.osmosis.mail.web;

import eu.osmosis.auth.core.RequiresPrivilege;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import work.osmosis.mail.domain.MadeFilter;
import work.osmosis.mail.domain.LabelDifference;
import work.osmosis.mail.domain.LabelDifferenceRepository;
import work.osmosis.mail.domain.MadeFilterRepository;
import work.osmosis.mail.domain.SeenMessage;
import work.osmosis.mail.domain.SeenMessageRepository;
import work.osmosis.mail.gmail.GmailClient;
import work.osmosis.mail.gmail.GoogleAuth;
import work.osmosis.mail.sort.Classifier;
import work.osmosis.mail.sort.Model;
import work.osmosis.mail.sort.Replay;
import work.osmosis.mail.sort.Sorter;

/** What the page reads, and what it can ask for: undo, decide again, move, check now, relearn, disconnect. */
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
    private final Replay replay;
    private final LabelDifferenceRepository differences;

    public ApiController(GoogleAuth auth, Sorter sorter, MadeFilterRepository made, SeenMessageRepository seen,
                         Replay replay, LabelDifferenceRepository differences) {
        this.replay = replay;
        this.differences = differences;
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
        // Only what the page draws: a filter taken back is gone from Gmail and from the page, and why a filter was
        // made, its scope and the email that started it stay in the database (they were a third of every answer).
        out.put("filters", made.findTop200ByOrderByCreatedAtDesc().stream()
                .filter(f -> f.getUndoneAt() == null).map(this::filter).toList());
        out.put("left", seen.findTop100ByOutcomeOrderBySeenAtDesc("LEFT").stream().map(this::left).toList());
        out.put("alone", seen.findTop100ByOutcomeOrderBySeenAtDesc("LABELLED").stream().map(this::alone).toList());
        // Emails whose labels are not what the rules give them, and what the last replay of the rules found.
        out.put("differs", replay.waiting().stream().map(this::differs).toList());
        out.put("replay", replay.last());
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

    /** Where to move something: the id of one of the owner's Gmail labels. */
    public record MoveTo(String labelId) { }

    /** Files this filter's senders under another label: the filter is taken back and remade there. */
    @RequiresPrivilege(EDIT)
    @PostMapping("/api/filters/{id}/move")
    public ResponseEntity<?> move(@PathVariable long id, @RequestBody MoveTo to) throws Exception {
        if (to == null || to.labelId() == null || to.labelId().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "No label picked."));
        }
        if (!made.existsById(id)) {
            return ResponseEntity.notFound().build();
        }
        try {
            return ResponseEntity.ok(filter(sorter.move(id, to.labelId())));
        } catch (Sorter.MoveRefused e) {
            return ResponseEntity.status(409).body(Map.of("error", e.getMessage()));
        }
    }

    /** Moves one email Mail labelled on its own, or left without a label, to another label. */
    @RequiresPrivilege(EDIT)
    @PostMapping("/api/emails/{id}/move")
    public ResponseEntity<?> moveEmail(@PathVariable String id, @RequestBody MoveTo to) throws Exception {
        if (to == null || to.labelId() == null || to.labelId().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "No label picked."));
        }
        if (!seen.existsById(id)) {
            return ResponseEntity.notFound().build();
        }
        try {
            SeenMessage m = sorter.moveEmail(id, to.labelId());
            return ResponseEntity.ok(alone(m));
        } catch (Sorter.MoveRefused e) {
            return ResponseEntity.status(409).body(Map.of("error", e.getMessage()));
        }
    }

    /** The label Mail put on this email alone is right: it leaves "To check" and stays where it is in Gmail. */
    @RequiresPrivilege(EDIT)
    @PostMapping("/api/emails/{id}/checked")
    public ResponseEntity<?> checked(@PathVariable String id) {
        SeenMessage m = seen.findById(id).orElse(null);
        if (m == null) {
            return ResponseEntity.notFound().build();
        }
        if (m.getCheckedAt() == null) {
            m.setCheckedAt(Instant.now());
            seen.save(m);
        }
        return ResponseEntity.ok("LEFT".equals(m.getOutcome()) ? left(m) : alone(m));
    }

    /** The labels this email has are right though the rules say otherwise: it keeps them, written down as its own. */
    @RequiresPrivilege(EDIT)
    @PostMapping("/api/differences/{id}/keep")
    public ResponseEntity<?> keepDifference(@PathVariable String id) throws Exception {
        if (!differences.existsById(id)) {
            return ResponseEntity.notFound().build();
        }
        replay.keep(id);
        return ResponseEntity.ok(Map.of("kept", true));
    }

    /** The rules are right about this email: it gets the labels they give it. */
    @RequiresPrivilege(EDIT)
    @PostMapping("/api/differences/{id}/follow")
    public ResponseEntity<?> followDifference(@PathVariable String id) throws Exception {
        LabelDifference d = differences.findById(id).orElse(null);
        if (d == null) {
            return ResponseEntity.notFound().build();
        }
        replay.follow(d);
        return ResponseEntity.ok(Map.of("followed", true));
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
     * The token the page needs before it may change anything. Part of the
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
        out.put("method", f.getMethod());
        out.put("triggerSubject", f.getTriggerSubject());
        out.put("createdAt", f.getCreatedAt());
        out.put("changed", f.getChangedCount());
        out.put("archives", f.getRemoveLabelIds() != null && f.getRemoveLabelIds().contains("INBOX"));
        out.put("forwardTo", f.getForwardTo());
        out.put("undoneAt", f.getUndoneAt());
        out.put("newLabel", f.getCreatedLabelId() != null);
        return out;
    }

    /** An email no label fitted well enough, left without one: why, and the closest label. */
    private Map<String, Object> left(SeenMessage m) {
        Map<String, Object> out = email(m);
        out.put("missed", m.getGapReason() != null);
        out.put("toCheck", m.toCheck());
        out.put("why", m.getNote());
        putLabel(out, "closest", m.getGuessLabel());
        return out;
    }

    /**
     * An email Claude labelled on its own, with no filter: a person's mail, or one the rules missed ({@code missed},
     * with why). Listed so every label Mail put on anything shows on the page.
     */
    private Map<String, Object> alone(SeenMessage m) {
        Map<String, Object> out = email(m);
        out.put("missed", m.getGapReason() != null);
        out.put("toCheck", m.toCheck());
        out.put("why", m.getGapReason());
        putLabel(out, "label", m.getGuessLabel());
        return out;
    }

    /** An email whose labels differ from the rules: what it has, and what the rules give it. */
    private Map<String, Object> differs(LabelDifference d) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", d.getGmailId());
        out.put("from", d.getFromHeader());
        out.put("subject", d.getSubject());
        out.put("seenAt", d.getFoundAt());
        out.put("has", d.has().stream().map(this::chip).toList());
        out.put("rules", d.rules().stream().map(this::chip).toList());
        return out;
    }

    private Map<String, Object> chip(String labelId) {
        Map<String, Object> out = new LinkedHashMap<>();
        GmailClient.Label label = sorter.label(labelId);
        out.put("label", label != null ? label.name() : labelId);
        out.put("background", label != null ? label.background() : null);
        return out;
    }

    private static Map<String, Object> email(SeenMessage m) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", m.getGmailId());
        out.put("from", m.getFromHeader());
        out.put("subject", m.getSubject());
        out.put("seenAt", m.getSeenAt());
        return out;
    }

    /** A label by name, with its Gmail colour when known. */
    private void putLabel(Map<String, Object> out, String key, String name) {
        out.put(key, name);
        GmailClient.Label label = name == null ? null : sorter.labelNamed(name);
        out.put(key + "Background", label != null ? label.background() : null);
    }
}
