package work.osmosis.mailsorter.sort;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import work.osmosis.mailsorter.domain.KnownHeader;
import work.osmosis.mailsorter.domain.KnownHeaderRepository;
import work.osmosis.mailsorter.gmail.GmailClient;
import work.osmosis.mailsorter.gmail.GmailClient.Filter;
import work.osmosis.mailsorter.gmail.GmailClient.Label;
import work.osmosis.mailsorter.gmail.GmailClient.Message;

/**
 * Builds the {@link Model} from the mailbox as it is now.
 *
 * <p>The samples follow one rule: under each label, the <b>latest messages from different
 * senders</b>, so one chatty sender cannot stand in for the whole label. A label with fewer
 * different senders than that is topped up with its latest repeat-sender mail. The user first set
 * 20 per label, then allowed more; 100 means far more of each label's senders and sites are known,
 * which is what lets a new sender be filed by who it is rather than by guessing from words.
 */
@Component
public class Learner {

    private static final Logger log = LoggerFactory.getLogger(Learner.class);

    /** Samples per label. */
    static final int PER_LABEL = 100;

    /** How far back under one label to look for different senders before settling for repeats. */
    static final int SCAN_LIMIT = 500;

    /** Unlabelled mail, the word reader's "none of the above". Same rule, a larger set. */
    static final int UNLABELLED = 200;
    static final String UNLABELLED_QUERY = "has:nouserlabels older_than:7d -in:sent -in:chats -in:drafts";

    private final GmailClient gmail;
    private final KnownHeaderRepository known;

    public Learner(GmailClient gmail, KnownHeaderRepository known) {
        this.gmail = gmail;
        this.known = known;
    }

    /** Sample messages fetched per parallel round while looking for different senders. */
    static final int CHUNK = 50;

    public Model learn() throws IOException, InterruptedException {
        return learn(step -> { });
    }

    /** @param progress told, in plain words, what is being read as it goes */
    public Model learn(Consumer<String> progress) throws IOException, InterruptedException {
        long started = System.currentTimeMillis();
        Map<String, String> userLabels = new LinkedHashMap<>();
        for (Label label : gmail.labels()) {
            if (label.isUser()) {
                userLabels.put(label.id(), label.name());
            }
        }
        List<Filter> filters = gmail.filters();
        Model model = new Model();
        model.addFilters(filters, userLabels);

        int done = 0;
        for (String labelId : model.labelNames.keySet()) {
            progress.accept("Learning your labels: " + model.labelName(labelId) + " ("
                    + (++done) + " of " + model.labelNames.size() + ")");
            for (Message m : sample(null, labelId, PER_LABEL)) {
                model.addSample(labelId, Sender.parse(m.from()), m.subject());
            }
        }
        progress.accept("Learning your labels: mail without a label");
        for (Message m : sample(UNLABELLED_QUERY, null, UNLABELLED)) {
            model.addSample(Model.NONE, Sender.parse(m.from()), m.subject());
        }
        log.info("Learned {} labels from {} filters and {} sample messages in {}s",
                model.labelNames.size(), filters.size(), model.samples,
                (System.currentTimeMillis() - started) / 1000);
        return model;
    }

    /**
     * Sender and subject for each id, in order: from what has been read before, asking Gmail only for
     * the rest. The labels on what comes back are not filled in; sampling does not need them.
     */
    List<Message> headers(List<String> ids) throws IOException, InterruptedException {
        Map<String, KnownHeader> have = new HashMap<>();
        known.findAllById(ids).forEach(h -> have.put(h.getGmailId(), h));
        List<String> missing = ids.stream().filter(id -> !have.containsKey(id)).toList();
        if (!missing.isEmpty()) {
            List<KnownHeader> fetched = new ArrayList<>();
            for (Message m : gmail.messages(missing)) {
                KnownHeader h = new KnownHeader(m.id(), clip(m.from()), clip(m.subject()), m.date());
                fetched.add(h);
                have.put(m.id(), h);
            }
            known.saveAll(fetched);
        }
        List<Message> out = new ArrayList<>();
        for (String id : ids) {
            KnownHeader h = have.get(id);
            if (h != null) {
                out.add(new Message(id, List.of(), nz(h.getFromHeader()), nz(h.getSubject()), h.getReceivedAt()));
            }
        }
        return out;
    }

    private static String clip(String s) {
        return s == null || s.length() <= 1000 ? s : s.substring(0, 1000);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    /**
     * The latest {@code wanted} messages from different senders; topped up with the latest
     * repeat-sender messages when there are not that many different senders within reach.
     */
    List<Message> sample(String query, String labelId, int wanted) throws IOException, InterruptedException {
        List<String> ids = gmail.search(query, labelId, SCAN_LIMIT);
        List<Message> unique = new ArrayList<>();
        List<Message> repeats = new ArrayList<>();
        Set<String> senders = new HashSet<>();
        for (int start = 0; start < ids.size() && unique.size() < wanted; start += CHUNK) {
            for (Message m : headers(ids.subList(start, Math.min(ids.size(), start + CHUNK)))) {
                if (unique.size() >= wanted) {
                    break;
                }
                String address = Sender.parse(m.from()).address();
                if (senders.add(address)) {
                    unique.add(m);
                } else if (repeats.size() < wanted) {
                    repeats.add(m);
                }
            }
        }
        List<Message> chosen = new ArrayList<>(unique);
        for (Message m : repeats) {
            if (chosen.size() >= wanted) {
                break;
            }
            chosen.add(m);
        }
        return chosen;
    }
}
