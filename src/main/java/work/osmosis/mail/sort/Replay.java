package work.osmosis.mail.sort;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import work.osmosis.mail.domain.KnownHeader;
import work.osmosis.mail.domain.KnownHeaderRepository;
import work.osmosis.mail.domain.LabelDifference;
import work.osmosis.mail.domain.LabelDifferenceRepository;
import work.osmosis.mail.domain.PinnedLabel;
import work.osmosis.mail.domain.PinnedLabelRepository;
import work.osmosis.mail.domain.SettingRepository;
import work.osmosis.mail.gmail.GmailClient;

/**
 * Proves the rule book still explains the mailbox. The rule book is the Gmail filters plus the pins (emails
 * decided one by one): an email's labels are its pin when it has one, else every label a matching filter adds.
 * Once a night the whole mailbox is run through it again and compared with the labels the emails really carry.
 * An email that differs waits under "To check": keep what it has (it is pinned) or let the rules have it.
 *
 * <p>Each filter is run as a Gmail search, so matching is Gmail's own and no message is opened: about 700 list
 * calls, at the pace the Gmail client keeps.
 */
@Component
public class Replay {

    private static final Logger log = LoggerFactory.getLogger(Replay.class);

    /** When the last replay finished and what it found, as "at|emails|pinned|differences". */
    static final String LAST = "replay.last";
    /** More than any mailbox this is for. */
    private static final int ALL = 200_000;
    /** New differences whose sender and subject are read in one night; more than this wait, listed without. */
    private static final int HEADERS = 200;

    private final GmailClient gmail;
    private final Sorter sorter;
    private final PinnedLabelRepository pins;
    private final LabelDifferenceRepository differences;
    private final KnownHeaderRepository known;
    private final SettingRepository settings;
    private final ZoneId zone;

    public Replay(GmailClient gmail, Sorter sorter, PinnedLabelRepository pins, LabelDifferenceRepository differences,
                  KnownHeaderRepository known, SettingRepository settings,
                  @Value("${mail.replay-zone:Europe/Amsterdam}") String zone) {
        this.gmail = gmail;
        this.sorter = sorter;
        this.pins = pins;
        this.differences = differences;
        this.known = known;
        this.settings = settings;
        this.zone = ZoneId.of(zone);
    }

    /** One email whose labels are not what the rule book gives it. */
    record Differs(String id, Set<String> has, Set<String> rules) { }

    /**
     * The Gmail search that finds what a filter's criteria match, or null when it has none this can run.
     * The same words Gmail's own "apply to matching conversations" uses.
     */
    static String query(JsonNode criteria) {
        List<String> parts = new ArrayList<>();
        for (String field : List.of("from", "to", "subject")) {
            String value = criteria.path(field).asText("");
            if (!value.isBlank()) {
                parts.add(field + ":(" + value + ")");
            }
        }
        String words = criteria.path("query").asText("");
        if (!words.isBlank()) {
            parts.add(words);
        }
        String not = criteria.path("negatedQuery").asText("");
        if (!not.isBlank()) {
            parts.add("-{" + not + "}");
        }
        if (criteria.path("hasAttachment").asBoolean(false)) {
            parts.add("has:attachment");
        }
        String size = criteria.path("sizeComparison").asText("");
        if (criteria.has("size") && ("larger".equals(size) || "smaller".equals(size))) {
            parts.add(size + ":" + criteria.path("size").asLong());
        }
        return parts.isEmpty() ? null : String.join(" ", parts);
    }

    /**
     * The rule book applied to every email: which ones do not carry what it gives them. Nothing here depends on
     * the order of anything or on the time of day: the same mailbox, filters and pins give the same answer.
     *
     * @param emails   every email looked at
     * @param has      the owner's labels each email carries now
     * @param byFilter the labels the matching filters add to each email
     * @param pinned   the labels of emails decided one by one; these win over the filters
     * @param labels   the owner's labels that exist; a pin naming a deleted label does not ask for it back
     */
    static List<Differs> compare(Collection<String> emails, Map<String, Set<String>> has,
                                 Map<String, Set<String>> byFilter, Map<String, Set<String>> pinned,
                                 Set<String> labels) {
        List<Differs> out = new ArrayList<>();
        for (String id : new TreeSet<>(emails)) {
            Set<String> actual = new TreeSet<>(has.getOrDefault(id, Set.of()));
            Set<String> rules = new TreeSet<>(pinned.containsKey(id) ? pinned.get(id) : byFilter.getOrDefault(id, Set.of()));
            rules.retainAll(labels);
            if (!rules.equals(actual)) {
                out.add(new Differs(id, actual, rules));
            }
        }
        return out;
    }

    /** Every few minutes: replays when none ran in the last 20 hours and it is night, or when none ever ran. */
    @Scheduled(initialDelay = 180_000, fixedDelay = 300_000)
    public void whenDue() {
        try {
            String last = settings.findById(LAST).map(s -> s.getValue()).orElse(null);
            if (last != null) {
                Instant at = Instant.parse(last.split("\\|")[0]);
                int hour = Instant.now().atZone(zone).getHour();
                if (at.isAfter(Instant.now().minus(Duration.ofHours(20))) || hour < 2 || hour >= 5) {
                    return;
                }
            }
            sorter.whileIdle("Comparing", this::run);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("Could not replay the rules over the mailbox: {}", e.getMessage());
        }
    }

    /** Replays the rule book over the mailbox and stores what differs. Run with no pass under way. */
    void run() throws IOException, InterruptedException {
        long started = System.currentTimeMillis();
        Map<String, String> labels = new TreeMap<>();
        for (GmailClient.Label label : gmail.labels()) {
            if (label.isUser()) {
                labels.put(label.id(), label.name());
            }
        }
        // The emails first: one that arrives after this is not in the list, so it cannot look half-labelled.
        Set<String> emails = new HashSet<>(gmail.search("-in:drafts -in:chats", null, ALL));
        Map<String, Set<String>> has = new HashMap<>();
        for (String labelId : labels.keySet()) {
            for (String id : gmail.search(null, labelId, ALL)) {
                if (emails.contains(id)) {
                    has.computeIfAbsent(id, k -> new TreeSet<>()).add(labelId);
                }
            }
        }
        Map<String, Set<String>> byFilter = new HashMap<>();
        int filters = 0;
        for (JsonNode filter : gmail.rawFilters()) {
            List<String> adds = new ArrayList<>();
            filter.path("action").path("addLabelIds").forEach(n -> {
                if (labels.containsKey(n.asText())) {
                    adds.add(n.asText());
                }
            });
            String query = query(filter.path("criteria"));
            if (adds.isEmpty() || query == null) {
                continue;
            }
            filters++;
            for (String id : gmail.search(query, null, ALL)) {
                if (emails.contains(id)) {
                    byFilter.computeIfAbsent(id, k -> new TreeSet<>()).addAll(adds);
                }
            }
        }
        Map<String, Set<String>> pinned = new HashMap<>();
        for (PinnedLabel pin : pins.findAll()) {
            pinned.put(pin.getGmailId(), pin.labels());
        }
        List<Differs> found = compare(emails, has, byFilter, pinned, labels.keySet());
        store(found);
        long pinnedHere = pinned.keySet().stream().filter(emails::contains).count();
        settings.write(LAST, Instant.now() + "|" + emails.size() + "|" + pinnedHere + "|" + found.size());
        log.info("Replayed {} filters over {} emails in {}s: {} follow the filters, {} are pinned, {} differ",
                filters, emails.size(), (System.currentTimeMillis() - started) / 1000,
                emails.size() - pinnedHere - found.stream().filter(d -> !pinned.containsKey(d.id())).count(),
                pinnedHere, found.size());
    }

    /** Keeps the list of differences as found now: settled ones go, new ones come with sender and subject. */
    private void store(List<Differs> found) throws IOException, InterruptedException {
        Map<String, Differs> now = new HashMap<>();
        found.forEach(d -> now.put(d.id(), d));
        List<LabelDifference> gone = new ArrayList<>();
        for (LabelDifference old : differences.findAll()) {
            Differs d = now.remove(old.getGmailId());
            if (d == null) {
                gone.add(old);
            } else if (!old.has().equals(d.has()) || !old.rules().equals(d.rules())) {
                old.set(d.has(), d.rules());
                differences.save(old);
            }
        }
        differences.deleteAll(gone);
        List<String> fresh = new ArrayList<>(new TreeSet<>(now.keySet()));
        Map<String, KnownHeader> headers = new HashMap<>();
        known.findAllById(fresh).forEach(h -> headers.put(h.getGmailId(), h));
        List<String> unread = fresh.stream().filter(id -> !headers.containsKey(id)).limit(HEADERS).toList();
        List<KnownHeader> read = new ArrayList<>();
        for (GmailClient.Message m : gmail.messages(unread)) {
            KnownHeader h = new KnownHeader(m.id(), clip(m.from()), clip(m.subject()), m.date());
            read.add(h);
            headers.put(m.id(), h);
        }
        known.saveAll(read);
        for (String id : fresh) {
            KnownHeader h = headers.get(id);
            Differs d = now.get(id);
            differences.save(new LabelDifference(id, h == null ? null : h.getFromHeader(), h == null ? null : h.getSubject(),
                    d.has(), d.rules()));
        }
    }

    /** The label an email has is right though the rules say otherwise: it is pinned as it is in Gmail now. */
    public void keep(String gmailId) throws IOException, InterruptedException {
        pins.save(new PinnedLabel(gmailId, Sorter.ownLabels(gmail.message(gmailId).labelIds()), PinnedLabel.OWNER));
        differences.deleteById(gmailId);
        log.info("Pinned one email as it is");
    }

    /** The rules are right: the email gets exactly the labels they give it. */
    public void follow(LabelDifference d) throws IOException, InterruptedException {
        Set<String> has = new TreeSet<>(Sorter.ownLabels(gmail.message(d.getGmailId()).labelIds()));
        Set<String> add = new TreeSet<>(d.rules());
        add.removeAll(has);
        has.removeAll(d.rules());
        if (!add.isEmpty() || !has.isEmpty()) {
            gmail.modify(List.of(d.getGmailId()), add, has);
        }
        differences.deleteById(d.getGmailId());
        log.info("Relabelled one email as the rules say");
    }

    /** The emails that differ, newest found first. */
    public List<LabelDifference> waiting() {
        return differences.findTop100ByOrderByFoundAtDesc();
    }

    /** What the last replay found: when, how many emails, how many pinned, how many differ; null before the first. */
    public Map<String, Object> last() {
        String last = settings.findById(LAST).map(s -> s.getValue()).orElse(null);
        if (last == null) {
            return null;
        }
        String[] p = last.split("\\|");
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("at", p[0]);
        out.put("emails", Integer.parseInt(p[1]));
        out.put("pinned", Integer.parseInt(p[2]));
        out.put("differ", Integer.parseInt(p[3]));
        return out;
    }

    private static String clip(String s) {
        return s == null ? null : s.length() > 1000 ? s.substring(0, 1000) : s;
    }
}
