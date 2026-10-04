package work.osmosis.mailsorter.sort;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import work.osmosis.mailsorter.domain.MadeFilter;
import work.osmosis.mailsorter.domain.MadeFilterRepository;
import work.osmosis.mailsorter.domain.SeenMessage;
import work.osmosis.mailsorter.domain.SeenMessageRepository;
import work.osmosis.mailsorter.gmail.GmailClient;
import work.osmosis.mailsorter.gmail.GmailClient.GmailException;
import work.osmosis.mailsorter.gmail.GmailClient.Message;
import work.osmosis.mailsorter.gmail.GoogleAuth;
import work.osmosis.mailsorter.sort.Classifier.Decision;
import work.osmosis.mailsorter.sort.Model.Template;

/**
 * The loop: every few minutes, find new mail that has no label, decide where each message belongs,
 * create the filter, and apply it to the older mail it matches. Also undo.
 *
 * <p>Everything that touches Gmail runs under one lock, so a pass, a relearn and an undo pressed on
 * the page never interleave.
 */
@Service
public class Sorter {

    private static final Logger log = LoggerFactory.getLogger(Sorter.class);

    /**
     * Mail with no label of the user's, however old: nothing is to stay unlabelled, and mail that
     * arrived before the sorter (or while it was down) counts as much as today's.
     */
    static final String NEW_UNLABELLED = "has:nouserlabels -in:sent -in:chats -in:drafts";

    /** How many of a new sender's latest subjects Claude is shown. */
    static final int SUBJECTS_SHOWN = 10;

    /** The most older messages a new filter is applied to in one go. */
    static final int RETRO_LIMIT = 5000;

    private final GmailClient gmail;
    private final GoogleAuth auth;
    private final Learner learner;
    private final BrandColour brandColour;
    private final LabelAdvisor advisor;
    private final MadeFilterRepository made;
    private final SeenMessageRepository seen;
    private final Duration relearnEvery;
    private final int maxFiltersPerDay;

    private final ReentrantLock lock = new ReentrantLock();
    private final ExecutorService background = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "sorter-now");
        t.setDaemon(true);
        return t;
    });

    private volatile Model model;
    private volatile Instant lastCheck;
    private volatile String lastProblem;
    private volatile String activity;
    /** Each label's colour in Gmail, by id, as of the last check: the page shows labels in them. */
    private volatile Map<String, GmailClient.Label> labels = Map.of();
    /** Set when a filter is undone to be decided again: the model still believes in it until relearned. */
    private volatile boolean relearnNext;

    public Sorter(GmailClient gmail, GoogleAuth auth, Learner learner, BrandColour brandColour, LabelAdvisor advisor,
                  MadeFilterRepository made,
                  SeenMessageRepository seen,
                  @Value("${sorter.relearn-every}") Duration relearnEvery,
                  @Value("${sorter.max-filters-per-day}") int maxFiltersPerDay) {
        this.gmail = gmail;
        this.auth = auth;
        this.learner = learner;
        this.brandColour = brandColour;
        this.advisor = advisor;
        this.made = made;
        this.seen = seen;
        this.relearnEvery = relearnEvery;
        this.maxFiltersPerDay = maxFiltersPerDay;
    }

    @Scheduled(initialDelay = 60_000, fixedDelayString = "${sorter.check-every}")
    public void scheduled() {
        runPass(false);
    }

    /** Starts a pass now, in the background. {@code relearn} rebuilds the model first. */
    public void runSoon(boolean relearn) {
        background.submit(() -> runPass(relearn));
    }

    private void runPass(boolean relearn) {
        if (!auth.isConnected() || !lock.tryLock()) {
            return;
        }
        try {
            if (relearn || relearnNext || model == null || model.builtAt().isBefore(Instant.now().minus(relearnEvery))) {
                activity = "Learning your labels";
                auth.rememberAccount(gmail.accountEmail());
                relearnNext = false;
                model = learner.learn(step -> activity = step);
            }
            activity = "Checking new mail";
            pass();
            lastCheck = Instant.now();
            lastProblem = null;
        } catch (GoogleAuth.NotConnectedException e) {
            lastProblem = e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("Sorting pass failed", e);
            lastProblem = e.getMessage();
        } finally {
            activity = null;
            lock.unlock();
        }
    }

    private void pass() throws IOException, InterruptedException {
        labels = gmail.labels().stream().collect(Collectors.toMap(GmailClient.Label::id, l -> l, (a, b) -> a));
        Classifier classifier = new Classifier(model, heldBack(made.findByUndoneAtIsNotNull()));
        // New senders, by filter key, with the message that brought each: Claude is asked about them
        // all at once at the end of the pass.
        Map<String, Asked> asking = new LinkedHashMap<>();

        for (String id : gmail.search(NEW_UNLABELLED, null, 200)) {
            // Mail left alone before (by the old rules, or the daily limit) is looked at again.
            if (seen.findById(id).map(r -> "FILED".equals(r.getOutcome())).orElse(false)) {
                continue;
            }
            Message message = gmail.message(id);
            // Labelled since the search ran — most often by a filter made earlier in this same pass.
            if (message.labelIds().stream().anyMatch(l -> l.startsWith("Label_"))) {
                continue;
            }
            Sender sender = Sender.parse(message.from());
            SeenMessage record = new SeenMessage(id);
            record.setFromHeader(clip(message.from(), 500));
            record.setSubject(clip(message.subject(), 500));
            record.setReceivedAt(message.date());
            record.setSeenAt(Instant.now());

            Decision decision = classifier.decide(sender, message.subject());
            if (Classifier.ASK.equals(decision.method())) {
                // One question per sender: its other messages are labelled by the filter its answer makes.
                asking.putIfAbsent(decision.from(), new Asked(decision, sender, message, record));
                continue;
            }
            if (!decision.file()) {
                leave(record, decision.reason(), decision.labelId());
                continue;
            }
            if (overDailyLimit()) {
                return;
            }
            file(decision, message, record);
        }
        if (!asking.isEmpty()) {
            ask(classifier, asking);
        }
    }

    /** The senders of undone filters, never to be filed again — except those undone to decide again. */
    static Set<String> heldBack(List<MadeFilter> undone) {
        return undone.stream().filter(f -> !f.isDecideAgain()).map(MadeFilter::getCriteriaFrom)
                .collect(Collectors.toSet());
    }

    private record Asked(Decision decision, Sender sender, Message message, SeenMessage record) { }

    /**
     * Asks Claude about the pass's new senders in one go and files each as it says. When Claude cannot
     * be reached they are left for the next pass: a wrong label is worse than one a few minutes late.
     */
    private void ask(Classifier classifier, Map<String, Asked> asking) throws IOException, InterruptedException {
        activity = "Asking Claude about " + asking.size() + (asking.size() == 1 ? " new sender" : " new senders");
        List<LabelAdvisor.Case> cases = new ArrayList<>();
        for (Asked a : asking.values()) {
            List<String> subjects = gmail.messages(gmail.search("from:(" + a.decision().from() + ")", null, SUBJECTS_SHOWN))
                    .stream().map(Message::subject).filter(s -> s != null && !s.isBlank()).distinct().toList();
            cases.add(new LabelAdvisor.Case(a.decision().from(), a.sender(), subjects.isEmpty() ? List.of(a.message().subject()) : subjects));
        }
        Map<String, LabelAdvisor.Advice> answers;
        try {
            answers = advisor.advise(model, cases);
        } catch (LabelAdvisor.AdvisorException e) {
            log.warn("Could not ask Claude about {} new senders: {}", asking.size(), e.getMessage());
            lastProblem = "Could not ask Claude, so " + asking.size() + " new senders wait for the next check. "
                    + e.getMessage();
            for (Asked a : asking.values()) {
                leave(a.record(), "Waiting for Claude: " + e.getMessage(), null);
            }
            return;
        }
        for (Map.Entry<String, Asked> e : asking.entrySet()) {
            Asked a = e.getValue();
            Decision decision = classifier.fromAdvice(a.decision(), answers.get(e.getKey().toLowerCase(java.util.Locale.ROOT)));
            if (!decision.file()) {
                leave(a.record(), decision.reason(), decision.labelId());
                continue;
            }
            if (overDailyLimit()) {
                return;
            }
            file(decision, a.message(), a.record());
        }
    }

    private boolean overDailyLimit() {
        if (made.countByCreatedAtAfter(Instant.now().minus(Duration.ofDays(1))) < maxFiltersPerDay) {
            return false;
        }
        // Not recorded as seen: it is picked up again once the day's allowance frees up.
        lastProblem = "Made " + maxFiltersPerDay + " filters in the last day, the daily limit. "
                + "The rest waits until tomorrow.";
        return true;
    }

    private void file(Decision decision, Message message, SeenMessage record) throws IOException, InterruptedException {
        MadeFilter filter = makeFilter(decision, message);
        record.setOutcome("FILED");
        record.setNote(clip(decision.reason(), 1000));
        record.setGuessLabel(filter.getLabelName());
        record.setMadeFilterId(filter.getId());
        seen.save(record);
    }

    private void leave(SeenMessage record, String why, String guessLabelId) {
        record.setOutcome("LEFT");
        record.setNote(clip(why, 1000));
        record.setGuessLabel(guessLabelId == null ? null : model.labelName(guessLabelId));
        seen.save(record);
    }

    private MadeFilter makeFilter(Decision decision, Message trigger) throws IOException, InterruptedException {
        Template template = decision.template();
        String labelId = decision.labelId();
        String labelName = labelId == null ? decision.newLabel() : model.labelName(labelId);
        String createdLabelId = null;
        if (labelId == null) {
            labelId = existingLabel(decision.newLabel());
            if (labelId == null) {
                // A label named after a company wears its colour; the shared Other label has none.
                BrandColour.Colour colour = "NEW_LABEL".equals(decision.method()) ? brandColour.of(decision.from()) : null;
                labelId = gmail.createLabel(decision.newLabel(), colour == null ? null : colour.background(),
                        colour == null ? null : colour.text());
                createdLabelId = labelId;
                log.info("Created label {} in {}", decision.newLabel(), colour == null ? "no colour" : colour.background());
            }
        }
        Set<String> add = new LinkedHashSet<>();
        add.add(labelId);
        List<String> remove = new ArrayList<>();
        String forward = null;
        if (template != null) {
            add.addAll(template.addLabelIds());
            remove.addAll(template.removeLabelIds());
            forward = template.forward();
        }
        String from = decision.from();

        String filterId;
        try {
            filterId = gmail.createFilter(from, List.copyOf(add), remove, forward);
        } catch (GmailException e) {
            if (forward == null || e.status >= 500) {
                throw e;
            }
            // Gmail can refuse a forward the account may not use any more; the label is what matters.
            log.warn("Filter with forward to {} refused ({}); making it without", forward, e.getMessage());
            forward = null;
            filterId = gmail.createFilter(from, List.copyOf(add), remove, null);
        }

        // Apply it to the older mail, the way Gmail's "also apply to matching conversations" does —
        // and remember exactly what changed, so undo can put back only that.
        String query = "from:(" + from + ")";
        Set<String> already = new HashSet<>(gmail.search(query, labelId, RETRO_LIMIT));
        List<String> changed = gmail.search(query, null, RETRO_LIMIT).stream()
                .filter(m -> !already.contains(m)).toList();
        List<String> archived = remove.contains("INBOX")
                ? intersect(gmail.search(query + " in:inbox", null, RETRO_LIMIT), changed) : List.of();
        List<String> markedRead = remove.contains("UNREAD")
                ? intersect(gmail.search(query + " is:unread", null, RETRO_LIMIT), changed) : List.of();
        gmail.modify(changed, add, remove);

        MadeFilter record = new MadeFilter();
        record.setGmailFilterId(filterId);
        record.setLabelId(labelId);
        record.setLabelName(labelName);
        record.setCreatedLabelId(createdLabelId);
        record.setCriteriaFrom(from);
        record.setScope(decision.scope().name());
        record.setReason(clip(decision.reason(), 1000));
        record.setMethod(decision.method());
        record.setConfidence(decision.confidence());
        record.setAddLabelIds(String.join(",", add));
        record.setRemoveLabelIds(String.join(",", remove));
        record.setForwardTo(forward);
        record.setTriggerMessageId(trigger.id());
        record.setTriggerFrom(clip(trigger.from(), 500));
        record.setTriggerSubject(clip(trigger.subject(), 500));
        record.setCreatedAt(Instant.now());
        record.setChangedMessageIds(String.join(",", changed));
        record.setChangedCount(changed.size());
        record.setArchivedMessageIds(String.join(",", archived));
        record.setMarkedReadMessageIds(String.join(",", markedRead));
        made.save(record);
        model.addMadeFilter(from, labelId, labelName, new Template(List.copyOf(add), remove, forward, from));
        log.info("Filter from:{} -> {} ({}); applied to {} older messages", from, record.getLabelName(),
                decision.method(), changed.size());
        return record;
    }

    /** A label made in Gmail since the last relearn, by hand or by an earlier pass, with this name. */
    private String existingLabel(String name) throws IOException, InterruptedException {
        return gmail.labels().stream().filter(l -> l.isUser() && l.name().equalsIgnoreCase(name))
                .map(GmailClient.Label::id).findFirst().orElse(null);
    }

    /**
     * Deletes the filter and takes its labels back off the messages it changed — only those — and
     * puts back into the inbox, and back to unread, what it archived or marked read.
     */
    public MadeFilter undo(long id) throws IOException, InterruptedException {
        return undo(id, false);
    }

    /**
     * Undoes the filter as above but, with {@code again}, does not hold its sender back: the sender's
     * mail is unlabelled once more, its record of having been filed is dropped, and the next check
     * relearns the labels and asks about it anew.
     */
    public MadeFilter undo(long id, boolean again) throws IOException, InterruptedException {
        lock.lockInterruptibly();
        try {
            MadeFilter filter = made.findById(id).orElseThrow();
            if (filter.getUndoneAt() != null) {
                return filter;
            }
            gmail.deleteFilter(filter.getGmailFilterId());
            gmail.modify(ids(filter.getChangedMessageIds()), List.of(), ids(filter.getAddLabelIds()));
            gmail.modify(ids(filter.getArchivedMessageIds()), List.of("INBOX"), List.of());
            gmail.modify(ids(filter.getMarkedReadMessageIds()), List.of("UNREAD"), List.of());
            if (filter.getCreatedLabelId() != null) {
                gmail.deleteLabel(filter.getCreatedLabelId());
            }
            filter.setUndoneAt(Instant.now());
            filter.setDecideAgain(again);
            made.save(filter);
            if (again) {
                seen.deleteAll(seen.findByMadeFilterId(filter.getId()));
                relearnNext = true;
            }
            log.info("Undid filter from:{} -> {}{}", filter.getCriteriaFrom(), filter.getLabelName(),
                    again ? ", to decide again" : "");
            return filter;
        } finally {
            lock.unlock();
        }
    }

    /** The label with this id as of the last check, or null. */
    public GmailClient.Label label(String id) {
        return id == null ? null : labels.get(id);
    }

    public Model model() {
        return model;
    }

    public Instant lastCheck() {
        return lastCheck;
    }

    public String lastProblem() {
        return lastProblem;
    }

    public String activity() {
        return activity;
    }

    private static List<String> intersect(List<String> a, List<String> b) {
        Set<String> keep = new HashSet<>(b);
        return a.stream().filter(keep::contains).toList();
    }

    private static List<String> ids(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        return Arrays.stream(csv.split(",")).filter(s -> !s.isBlank()).toList();
    }

    private static String clip(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
