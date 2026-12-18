package work.osmosis.mail.sort;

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
import work.osmosis.mail.domain.KnownLabel;
import work.osmosis.mail.domain.KnownLabelRepository;
import work.osmosis.mail.domain.MadeFilter;
import work.osmosis.mail.domain.MadeFilterRepository;
import work.osmosis.mail.domain.PinnedLabel;
import work.osmosis.mail.domain.PinnedLabelRepository;
import work.osmosis.mail.domain.SeenMessage;
import work.osmosis.mail.domain.SeenMessageRepository;
import work.osmosis.mail.domain.SettingRepository;
import work.osmosis.mail.gmail.GmailClient;
import work.osmosis.mail.gmail.GmailClient.GmailException;
import work.osmosis.mail.gmail.GmailClient.Message;
import work.osmosis.mail.gmail.GoogleAuth;
import work.osmosis.mail.sort.Classifier.Decision;
import work.osmosis.mail.sort.Model.Template;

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

    /** How a filter came about when the owner moved it to another label. */
    static final String OWNER = "OWNER";

    /** How many of a new sender's latest subjects Claude is shown. */
    static final int SUBJECTS_SHOWN = 10;

    /** The most older messages a new filter is applied to in one go. */
    static final int RETRO_LIMIT = 5000;

    private final GmailClient gmail;
    private final GoogleAuth auth;
    private final Learner learner;
    private final BrandColour brandColour;
    private final LabelAdvisor advisor;
    private final MissedMail missed;
    private final Leader leader;
    private final MadeFilterRepository made;
    private final SeenMessageRepository seen;
    private final KnownLabelRepository knownLabels;
    private final SettingRepository settings;
    private final Duration relearnEvery;
    private final int maxFiltersPerDay;

    private final ReentrantLock lock = new ReentrantLock();
    private final PinnedLabelRepository pins;
    private final ExecutorService background = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "sorter-now");
        t.setDaemon(true);
        return t;
    });

    private volatile Model model;
    /** The job group, where personal mail goes and Claude's instructions, read from the database each pass. */
    private volatile Guidance guidance = Guidance.DEFAULT;
    private volatile Instant lastCheck;
    private volatile String lastProblem;
    /** A problem met during the pass under way (Claude unreachable, the daily limit), shown once it ends. */
    private volatile String passProblem;
    private volatile String activity;
    /** The setting that holds when the last pass finished. */
    static final String LAST_CHECK = "last-check";

    private void keepLastCheck(Instant at) {
        try {
            settings.write(LAST_CHECK, at.toString());
        } catch (RuntimeException e) {
            log.warn("Could not keep the time of the last check: {}", e.getMessage());
        }
    }

    /** How often labels' names and colours are read from Gmail: they hardly ever change. */
    static final Duration LABELS_EVERY = Duration.ofDays(1);

    /**
     * Each label's name and colours in Gmail, by id, for the page; null until read from the database.
     * Kept there too, so a restart does not leave every label grey until Gmail is asked again.
     */
    private volatile Map<String, GmailClient.Label> labels;
    private volatile Instant labelsReadAt = Instant.EPOCH;
    /** Set when a filter is undone to be decided again: the model still believes in it until relearned. */
    private volatile boolean relearnNext;

    public Sorter(GmailClient gmail, GoogleAuth auth, Learner learner, BrandColour brandColour, LabelAdvisor advisor,
                  MissedMail missed, Leader leader,
                  MadeFilterRepository made,
                  SeenMessageRepository seen,
                  KnownLabelRepository knownLabels,
                  SettingRepository settings,
                  PinnedLabelRepository pins,
                  @Value("${mail.relearn-every}") Duration relearnEvery,
                  @Value("${mail.max-filters-per-day}") int maxFiltersPerDay) {
        this.gmail = gmail;
        this.auth = auth;
        this.learner = learner;
        this.brandColour = brandColour;
        this.advisor = advisor;
        this.missed = missed;
        this.leader = leader;
        this.made = made;
        this.seen = seen;
        this.knownLabels = knownLabels;
        this.settings = settings;
        this.pins = pins;
        this.relearnEvery = relearnEvery;
        this.maxFiltersPerDay = maxFiltersPerDay;
    }

    @Scheduled(initialDelay = 60_000, fixedDelayString = "${mail.check-every}")
    public void scheduled() {
        runPass(false);
    }

    /** Where Gmail's change history stood at the last look; null until the first. */
    private volatile String historyId;

    /**
     * Asks Gmail every few seconds whether anything changed, and starts a pass the moment new mail is
     * in, instead of waiting for the next scheduled one. Asking costs next to nothing; a pass does not.
     */
    @Scheduled(initialDelay = 60_000, fixedDelayString = "${mail.watch-every}")
    public void watch() {
        // A pass under way now finds the new mail itself, or the next look sees it again.
        if (!auth.isConnected() || lock.isLocked()) {
            return;
        }
        try {
            if (historyId == null) {
                historyId = gmail.historyId();
                return;
            }
            GmailClient.Changes changes = gmail.changesSince(historyId);
            if (changes == null) {
                // Too far behind to say what changed (down for a week): look at everything once.
                historyId = gmail.historyId();
                runPass(false);
            } else if (!changes.newMail() || runPass(false)) {
                historyId = changes.historyId();
            }
        } catch (GoogleAuth.NotConnectedException e) {
            // The page says so; nothing to watch until reconnected.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("Could not ask Gmail what changed: {}", e.getMessage());
        }
    }

    /** Starts a pass now, in the background. {@code relearn} rebuilds the model first. */
    public void runSoon(boolean relearn) {
        background.submit(() -> runPass(relearn));
    }

    /** Work on the whole mailbox that must not run beside a pass. */
    public interface Task {
        void run() throws Exception;
    }

    /**
     * Runs {@code task} with no pass under way, waiting for one to finish first; new mail waits meanwhile.
     * Whether it ran: not when Gmail is not connected or the other copy does the work.
     */
    public boolean whileIdle(String doing, Task task) throws Exception {
        if (!auth.isConnected() || !leader.holds()) {
            return false;
        }
        lock.lockInterruptibly();
        try {
            activity = doing;
            task.run();
            return true;
        } finally {
            activity = null;
            lock.unlock();
        }
    }

    /** Runs a pass unless one is running already; whether it ran. */
    private boolean runPass(boolean relearn) {
        // While a deploy runs two copies, only the one holding the lock touches Gmail.
        if (!auth.isConnected() || !leader.holds() || !lock.tryLock()) {
            return false;
        }
        try {
            if (relearn || relearnNext || model == null || model.builtAt().isBefore(Instant.now().minus(relearnEvery))) {
                activity = "Learning";
                auth.rememberAccount(gmail.accountEmail());
                relearnNext = false;
                model = learner.learn(step -> activity = step);
            }
            activity = "Checking";
            passProblem = null;
            pass();
            lastCheck = Instant.now();
            lastProblem = passProblem;
            keepLastCheck(lastCheck);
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
        return true;
    }

    private void pass() throws IOException, InterruptedException {
        freshenLabels();
        guidance = Guidance.from(settings);
        Classifier classifier = new Classifier(model, heldBack(made.findByUndoneAtIsNotNull()), guidance);
        // New senders, by filter key, with the message that brought each: Claude is asked about them
        // all at once at the end of the pass.
        Map<String, Asked> asking = new LinkedHashMap<>();
        // Mail no rule could place: Claude labels each email alone at the end of the pass.
        List<Unplaced> unplaced = new ArrayList<>();

        for (String id : gmail.search(NEW_UNLABELLED, null, 200)) {
            // Mail left alone before (by the old rules, or the daily limit) is looked at again. Mail
            // Claude was already asked about alone is not: never the same email to Claude twice, and
            // one labelled alone and since unlabelled by hand stays as you left it.
            if (seen.findById(id).map(r -> DONE.contains(r.getOutcome()) || r.getGapReason() != null).orElse(false)) {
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

            Decision decision = classifier.decide(sender, message.subject(), message.copied());
            if (Classifier.ASK.equals(decision.method())) {
                // One question per sender: its other messages are labelled by the filter its answer makes.
                asking.putIfAbsent(decision.from(), new Asked(decision, sender, message, record));
                continue;
            }
            if (decision.isGap()) {
                unplaced.add(new Unplaced(message, sender, record, decision.reason(), false, false));
                continue;
            }
            if (decision.isAlone()) {
                unplaced.add(new Unplaced(message, sender, record, decision.reason(), false, true));
                continue;
            }
            if (!decision.file()) {
                leave(record, decision.reason(), decision.labelId());
                continue;
            }
            if (overDailyLimit()) {
                labelAlone(unplaced);
                return;
            }
            file(decision, message, record);
        }
        if (!asking.isEmpty()) {
            ask(classifier, asking, unplaced);
        }
        labelAlone(unplaced);
    }

    /** What a message's record says once it has a label: by a filter, or alone. */
    private static final Set<String> DONE = Set.of("FILED", "LABELLED");

    /**
     * {@code asked}: Claude already saw this email this pass, as its sender's latest mail.
     * {@code expected}: rules are not meant to place it, so once labelled it is no gap in them.
     */
    private record Unplaced(Message message, Sender sender, SeenMessage record, String reason, boolean asked,
                            boolean expected) { }

    /**
     * Nothing is to stay unlabelled: Claude labels each email the rules could not place, that email
     * only, and the rules-fixing session is told about it. Each email goes to Claude once: one Claude
     * has seen is never asked about again, only one it could not be reached for.
     */
    private void labelAlone(List<Unplaced> unplaced) throws IOException, InterruptedException {
        List<Unplaced> toAsk = unplaced.stream().filter(u -> !u.asked()).toList();
        Map<String, LabelAdvisor.Advice> answers = Map.of();
        boolean reached = true;
        if (!toAsk.isEmpty()) {
            activity = "Asking Claude about " + count(toAsk.size(), "email");
            List<LabelAdvisor.Case> cases = toAsk.stream().map(u -> new LabelAdvisor.Case(u.message().id(), u.sender(),
                    java.util.Collections.singletonList(u.message().subject()), copiedSites(u), linkHosts(u))).toList();
            try {
                answers = advisor.adviseEmails(model, guidance, cases);
                missed.claudeAnswered();
            } catch (LabelAdvisor.AdvisorException e) {
                reached = false;
                missed.claudeFailed();
                log.warn("Could not ask Claude to label {} emails the rules left: {}", toAsk.size(), e.getMessage());
            }
        }
        for (Unplaced u : unplaced) {
            if (!u.asked() && !reached) {
                // Claude never saw it: asked again on the next pass.
                leave(u.record(), u.reason(), null);
                continue;
            }
            if (!u.expected()) {
                u.record().setGapReason(clip(u.reason(), 500));
            }
            if (u.asked() || labelOne(u, answers.get(u.message().id().toLowerCase(java.util.Locale.ROOT))) == null) {
                u.record().setGapReason(clip(u.reason(), 500));
                leave(u.record(), u.reason(), null);
            }
        }
        missed.flush();
    }

    /**
     * The company sites an email was also addressed to (Cc, Reply-To): an HR platform's mail can name the
     * employer only there. Sites only, never addresses; mailbox providers and the sender's own site are left out.
     */
    private static List<String> copiedSites(Unplaced u) {
        return u.message().copied().stream().map(a -> Sender.parse("<" + a + ">"))
                .filter(s -> s.isKnown() && !s.shared() && !s.site().equals(u.sender().site()))
                .map(Sender::site).distinct().toList();
    }

    /**
     * Where the links of mail from a platform that writes for many companies go: a candidate-portal email
     * can name the company only in its link, and be guessed into another company's label. Other senders'
     * bodies are not read.
     */
    private List<String> linkHosts(Unplaced u) {
        if (!HiringPlatform.isOne(u.sender())) {
            return List.of();
        }
        try {
            return gmail.linkHosts(u.message().id(), 8);
        } catch (IOException e) {
            log.warn("Could not read where the links of {} go: {}", u.message().id(), e.getMessage());
            return List.of();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return List.of();
        }
    }

    /** Puts Claude's label on this one email, making the label if it is new; its name, or null. */
    private String labelOne(Unplaced u, LabelAdvisor.Advice advice) throws IOException, InterruptedException {
        String name = advice == null ? null : advice.label() != null ? advice.label() : advice.newLabel();
        if (name == null) {
            return null;
        }
        name = name.replaceAll("\\s*/\\s*", "/").replaceAll("^/+|/+$", "").trim();
        String labelId = model.labelIdNamed(name);
        if (labelId == null && u.sender().shared()) {
            // A person, not a company: no label per person.
            name = guidance.personal();
            labelId = model.labelIdNamed(name);
        }
        if (labelId == null) {
            labelId = existingLabel(name);
        }
        if (labelId == null) {
            String leaf = name.substring(name.lastIndexOf('/') + 1);
            String colourSite = guidance.underJobs(name) ? HiringPlatform.guessSite(leaf)
                    : u.sender().shared() ? null : u.sender().site();
            BrandColour.Colour colour = colourSite == null ? null : brandColour.of(colourSite);
            labelId = gmail.createLabel(name, colour == null ? null : colour.background(), colour == null ? null : colour.text());
            labelsReadAt = Instant.EPOCH;
            log.info("Created label {} in {}", name, colour == null ? "no colour" : colour.background());
        }
        gmail.modify(List.of(u.message().id()), List.of(labelId), List.of());
        // Decided for this email alone: written down, so replaying the rules gives it this label again.
        pins.save(new PinnedLabel(u.message().id(), List.of(labelId), PinnedLabel.CLAUDE));
        SeenMessage record = u.record();
        record.setOutcome("LABELLED");
        record.setNote(clip("The rules left it: " + u.reason() + " Claude labelled this email alone"
                + (advice.why() == null ? "." : ": " + advice.why().replaceAll("[.\\s]+$", "") + "."), 1000));
        record.setGuessLabel(name);
        seen.save(record);
        log.info("Labelled one email from {} -> {} (CLAUDE, no filter); the rules left it: {}", u.sender().address(), name, u.reason());
        return name;
    }

    /** The senders of undone filters, never to be filed again — except those undone to decide again. */
    static Set<String> heldBack(List<MadeFilter> undone) {
        return undone.stream().filter(f -> !f.isDecideAgain())
                .map(f -> Classifier.key(f.getCriteriaFrom(), f.getCriteriaQuery()))
                .collect(Collectors.toSet());
    }

    private record Asked(Decision decision, Sender sender, Message message, SeenMessage record) { }

    /**
     * Asks Claude about the pass's new senders in one go and files each as it says. When Claude cannot
     * be reached they are left for the next pass: a wrong label is worse than one a few minutes late.
     */
    private void ask(Classifier classifier, Map<String, Asked> asking, List<Unplaced> unplaced) throws IOException, InterruptedException {
        activity = "Asking Claude about " + count(asking.size(), "sender");
        List<LabelAdvisor.Case> cases = new ArrayList<>();
        for (Asked a : asking.values()) {
            List<String> subjects = gmail.messages(gmail.search("from:(" + a.decision().from() + ")", null, SUBJECTS_SHOWN))
                    .stream().map(Message::subject).filter(s -> s != null && !s.isBlank()).distinct().toList();
            cases.add(new LabelAdvisor.Case(a.decision().from(), a.sender(), subjects.isEmpty() ? List.of(a.message().subject()) : subjects));
        }
        Map<String, LabelAdvisor.Advice> answers;
        try {
            answers = advisor.advise(model, guidance, cases);
            missed.claudeAnswered();
        } catch (LabelAdvisor.AdvisorException e) {
            missed.claudeFailed();
            log.warn("Could not ask Claude about {} new senders: {}", asking.size(), e.getMessage());
            passProblem = "Could not ask Claude, so " + asking.size() + " new senders wait for the next check. "
                    + e.getMessage();
            for (Asked a : asking.values()) {
                leave(a.record(), "Waiting for Claude: " + e.getMessage(), null);
            }
            return;
        }
        for (Map.Entry<String, Asked> e : asking.entrySet()) {
            Asked a = e.getValue();
            Decision decision = classifier.fromAdvice(a.decision(), a.sender(), answers.get(e.getKey().toLowerCase(java.util.Locale.ROOT)));
            if (decision.isGap()) {
                unplaced.add(new Unplaced(a.message(), a.sender(), a.record(), decision.reason(), true, false));
                continue;
            }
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
        passProblem = "Made " + maxFiltersPerDay + " filters in the last day, the daily limit. "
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
                String colourSite = switch (decision.method()) {
                    case "NEW_LABEL" -> decision.from().substring(decision.from().indexOf('@') + 1);
                    case "HIRING" -> HiringPlatform.guessSite(labelName.substring(labelName.lastIndexOf('/') + 1));
                    default -> null;
                };
                BrandColour.Colour colour = colourSite == null ? null : brandColour.of(colourSite);
                labelId = gmail.createLabel(decision.newLabel(), colour == null ? null : colour.background(),
                        colour == null ? null : colour.text());
                createdLabelId = labelId;
                labelsReadAt = Instant.EPOCH; // the page should show the new label as Gmail has it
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
        String words = decision.query();

        String filterId;
        try {
            filterId = gmail.createFilter(from, words, List.copyOf(add), remove, forward);
        } catch (GmailException e) {
            if (forward == null || e.status >= 500) {
                throw e;
            }
            // Gmail can refuse a forward the account may not use any more; the label is what matters.
            log.warn("Filter with forward to {} refused ({}); making it without", forward, e.getMessage());
            forward = null;
            filterId = gmail.createFilter(from, words, List.copyOf(add), remove, null);
        }

        // Apply it to the older mail, the way Gmail's "also apply to matching conversations" does —
        // and remember exactly what changed, so undo can put back only that.
        String query = "from:(" + from + ")" + (words == null ? "" : " " + words);
        Set<String> already = new HashSet<>(gmail.search(query, labelId, RETRO_LIMIT));
        List<String> matching = gmail.search(query, null, RETRO_LIMIT).stream()
                .filter(m -> !already.contains(m)).toList();
        // An email decided on its own keeps its labels whatever a later filter says.
        Set<String> pinned = pins.findAllById(matching).stream().map(PinnedLabel::getGmailId).collect(Collectors.toSet());
        List<String> changed = matching.stream().filter(m -> !pinned.contains(m)).toList();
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
        record.setCriteriaQuery(words);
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
        if (words == null) {
            model.addMadeFilter(from, labelId, labelName, new Template(List.copyOf(add), remove, forward, from));
        }
        log.info("Filter from:{}{} -> {} ({}); applied to {} older messages", from, words == null ? "" : " " + words, record.getLabelName(),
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
            revert(filter);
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

    /** Deletes the filter in Gmail and puts back only what it changed: its labels, the inbox, unread. */
    private void revert(MadeFilter filter) throws IOException, InterruptedException {
        gmail.deleteFilter(filter.getGmailFilterId());
        gmail.modify(ids(filter.getChangedMessageIds()), List.of(), ids(filter.getAddLabelIds()));
        gmail.modify(ids(filter.getArchivedMessageIds()), List.of("INBOX"), List.of());
        gmail.modify(ids(filter.getMarkedReadMessageIds()), List.of("UNREAD"), List.of());
        if (filter.getCreatedLabelId() != null && unused(filter.getCreatedLabelId())) {
            gmail.deleteLabel(filter.getCreatedLabelId());
        }
    }

    /** Refused: the filter or email cannot be moved as asked (gone, taken back, or no such label). */
    public static class MoveRefused extends RuntimeException {
        public MoveRefused(String message) {
            super(message);
        }
    }

    /**
     * Files a filter's senders under another label, as the owner picked: the filter is taken back as Undo does (its
     * labels off the mail it changed, inbox and unread put back), and a new one for the same senders files their mail,
     * older mail included, under the picked label with that label's usual actions. The sender is not held back, and
     * the next check relearns the labels so the rest of the site follows.
     */
    public MadeFilter move(long id, String labelId) throws IOException, InterruptedException {
        lock.lockInterruptibly();
        try {
            MadeFilter old = made.findById(id).orElseThrow(() -> new MoveRefused("No such filter."));
            if (old.getUndoneAt() != null) {
                throw new MoveRefused("This filter was taken back already.");
            }
            if (labelId.equals(old.getLabelId())) {
                return old;
            }
            if (model == null) {
                throw new MoveRefused("Mail has not read the labels yet; try again after the next check.");
            }
            GmailClient.Label target = userLabel(labelId);
            revert(old);
            old.setUndoneAt(Instant.now());
            old.setDecideAgain(true);
            made.save(old);
            Decision decision = new Decision(true, labelId, old.getCriteriaFrom(),
                    old.getScope() == null ? Classifier.Scope.ADDRESS : Classifier.Scope.valueOf(old.getScope()), OWNER, 1,
                    "You moved it here from " + old.getLabelName() + ".", model.labelTemplate.get(labelId), null,
                    old.getCriteriaQuery());
            Message trigger = new Message(old.getTriggerMessageId(), List.of(), old.getTriggerFrom(), old.getTriggerSubject(), null);
            MadeFilter moved = makeFilter(decision, trigger);
            List<SeenMessage> filed = seen.findByMadeFilterId(old.getId());
            filed.forEach(r -> {
                r.setMadeFilterId(moved.getId());
                r.setGuessLabel(target.name());
            });
            seen.saveAll(filed);
            relearnNext = true;
            log.info("Moved filter from:{} from {} to {}", old.getCriteriaFrom(), old.getLabelName(), target.name());
            return moved;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Moves one email Mail labelled on its own (or left without a label) to the label the owner picked: Mail's label
     * comes off, the picked one goes on, and no filter is made. Marked as labelled, so it is never looked at again.
     */
    public SeenMessage moveEmail(String gmailId, String labelId) throws IOException, InterruptedException {
        lock.lockInterruptibly();
        try {
            SeenMessage record = seen.findById(gmailId).orElseThrow(() -> new MoveRefused("No such email."));
            if (!"LABELLED".equals(record.getOutcome()) && !"LEFT".equals(record.getOutcome())) {
                throw new MoveRefused("This email was filed by a filter; move the filter instead.");
            }
            GmailClient.Label target = userLabel(labelId);
            List<String> remove = new ArrayList<>();
            if ("LABELLED".equals(record.getOutcome()) && record.getGuessLabel() != null) {
                GmailClient.Label was = labelNamed(record.getGuessLabel());
                if (was == null) {
                    was = gmail.labels().stream().filter(l -> l.isUser() && l.name().equalsIgnoreCase(record.getGuessLabel()))
                            .findFirst().orElse(null);
                }
                if (was != null && !was.id().equals(labelId)) {
                    remove.add(was.id());
                }
            }
            gmail.modify(List.of(gmailId), List.of(labelId), remove);
            pins.save(new PinnedLabel(gmailId, ownLabels(gmail.message(gmailId).labelIds()), PinnedLabel.OWNER));
            record.setOutcome("LABELLED");
            // Moved by the owner, so looked at: it leaves "To check".
            record.setCheckedAt(Instant.now());
            record.setGuessLabel(target.name());
            record.setNote(clip("You moved it to " + target.name() + ".", 1000));
            seen.save(record);
            log.info("Moved one email to {} by hand", target.name());
            return record;
        } finally {
            lock.unlock();
        }
    }

    /** The user label with this id in Gmail now, or a refusal. */
    /** Of the labels on a message, the owner's own: Gmail's (INBOX, UNREAD, the categories) have names for ids. */
    public static List<String> ownLabels(List<String> labelIds) {
        return labelIds.stream().filter(id -> id.startsWith("Label_")).sorted().toList();
    }

    private GmailClient.Label userLabel(String labelId) throws IOException, InterruptedException {
        return gmail.labels().stream().filter(l -> l.isUser() && l.id().equals(labelId)).findFirst()
                .orElseThrow(() -> new MoveRefused("No such label in Gmail."));
    }

    /**
     * Whether a label the filter made is empty and no filter files to it any more: only then is it deleted with the
     * filter. Another filter may have taken it up since, or an email been labelled with it on its own, and deleting
     * it would strip those emails and break that filter.
     */
    private boolean unused(String labelId) throws IOException, InterruptedException {
        boolean filed = gmail.filters().stream().anyMatch(f -> f.addLabelIds() != null && f.addLabelIds().contains(labelId));
        if (filed) {
            log.info("Keeping label {}: another filter still files to it", labelId);
            return false;
        }
        if (!gmail.search(null, labelId, 1).isEmpty()) {
            log.info("Keeping label {}: mail still carries it", labelId);
            return false;
        }
        return true;
    }

    /** The label with this id as last read, or null. */
    public GmailClient.Label label(String id) {
        if (id == null) {
            return null;
        }
        freshenLabels();
        return labels.get(id);
    }

    /** The label with this name as last read (ignoring case), or null. */
    public GmailClient.Label labelNamed(String name) {
        if (name == null) {
            return null;
        }
        freshenLabels();
        return labels.values().stream().filter(l -> l.name().equalsIgnoreCase(name)).findFirst().orElse(null);
    }

    /** Reads the labels from the database once, and from Gmail when what is known is a day old. */
    private synchronized void freshenLabels() {
        if (labels == null) {
            List<KnownLabel> known = knownLabels.findAll();
            labels = known.stream().collect(Collectors.toMap(KnownLabel::getLabelId,
                    k -> new GmailClient.Label(k.getLabelId(), k.getName(), "user", k.getBackground(), k.getTextColour()),
                    (a, b) -> a));
            labelsReadAt = known.stream().map(KnownLabel::getReadAt).filter(t -> t != null)
                    .min(Instant::compareTo).orElse(Instant.EPOCH);
        }
        Instant now = Instant.now();
        if (labelsReadAt.isAfter(now.minus(LABELS_EVERY)) || !auth.isConnected()) {
            return;
        }
        try {
            List<GmailClient.Label> read = gmail.labels().stream().filter(GmailClient.Label::isUser).toList();
            labels = read.stream().collect(Collectors.toMap(GmailClient.Label::id, l -> l, (a, b) -> a));
            knownLabels.deleteAllInBatch();
            knownLabels.saveAll(read.stream()
                    .map(l -> new KnownLabel(l.id(), l.name(), l.background(), l.text(), now)).toList());
            labelsReadAt = now;
        } catch (IOException e) {
            // Keep what is known, and try again in an hour rather than on every page load.
            log.warn("Could not read the labels' colours: {}", e.getMessage());
            labelsReadAt = now.minus(LABELS_EVERY).plus(Duration.ofHours(1));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public Model model() {
        return model;
    }

    /**
     * When the last pass finished. Kept in the database too, so the page still says it after a restart, and the
     * copy that does not hold the Gmail lock during a deploy shows the same time as the one that does.
     */
    public Instant lastCheck() {
        Instant known = lastCheck;
        if (known != null) {
            return known;
        }
        try {
            return settings.read(LAST_CHECK).map(Instant::parse).orElse(null);
        } catch (RuntimeException e) {
            return null;
        }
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

    private static String count(int n, String thing) {
        return n + " " + thing + (n == 1 ? "" : "s");
    }
}
