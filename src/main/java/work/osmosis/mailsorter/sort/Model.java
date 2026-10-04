package work.osmosis.mailsorter.sort;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import work.osmosis.mailsorter.gmail.GmailClient.Filter;

/**
 * Everything learned about how the mailbox is organised: which labels filters file mail under,
 * which senders already belong to which label, and the words typical of each label.
 *
 * <p>Built from the existing filters and a sample of the mail already under each label, and added
 * to as the sorter makes filters of its own. Not thread-safe; the sorter is its only user and runs
 * one pass at a time.
 */
public class Model {

    /** The class for mail that carries no label at all, used only by the word reader. */
    public static final String NONE = "";

    /**
     * How much an existing filter counts for, against one sample message. A filter is a deliberate
     * statement — "everything from amazon.nl is an order" — and outweighs a few stray examples.
     */
    static final double FILTER_WEIGHT = 3;

    enum Level { ADDRESS, SITE, BRAND }

    /** The labels filters file mail under, by id: the only labels the sorter will ever choose. */
    final Map<String, String> labelNames = new LinkedHashMap<>();

    /** Every label of the user's, by id, filed under by a filter or not: where new labels nest. */
    final Map<String, String> allLabels = new LinkedHashMap<>();

    /** Per level, per key (an address, a site or a brand): label id to accumulated weight. */
    final Map<Level, Map<String, Map<String, Double>>> evidence = new HashMap<>();

    /** Per level and key, the filter that first gave the evidence, used as the template for actions. */
    final Map<Level, Map<String, Template>> filterAt = new HashMap<>();

    /** The usual actions of a filter that adds this label, for when no particular filter applies. */
    final Map<String, Template> labelTemplate = new HashMap<>();

    /** Per label, the sites its mail comes from: few means it is one company's label (Banking/Southbank). */
    final Map<String, Set<String>> labelSites = new HashMap<>();

    /** Word reader: per class, per token, how many sample messages contained it. */
    final Map<String, Map<String, Integer>> tokenCounts = new HashMap<>();
    final Map<String, Integer> tokenTotals = new HashMap<>();
    final Map<String, Integer> docCounts = new HashMap<>();
    final Set<String> vocabulary = new HashSet<>();

    int samples;
    final Instant builtAt = Instant.now();

    /** The actions a new filter copies. */
    public record Template(List<String> addLabelIds, List<String> removeLabelIds, String forward, String from) {
    }

    Model() {
        for (Level level : Level.values()) {
            evidence.put(level, new HashMap<>());
            filterAt.put(level, new HashMap<>());
        }
    }

    public Map<String, String> labelNames() {
        return labelNames;
    }

    public int samples() {
        return samples;
    }

    public Instant builtAt() {
        return builtAt;
    }

    public String labelName(String labelId) {
        return labelNames.getOrDefault(labelId, labelId);
    }

    /**
     * Reads the existing filters: which labels they file under, and — for the ones that decide on the
     * sender alone — which senders, sites and brands already have a home.
     */
    void addFilters(List<Filter> filters, Map<String, String> userLabels) {
        allLabels.putAll(userLabels);
        Map<String, Map<Template, Integer>> actionCounts = new HashMap<>();
        for (Filter filter : filters) {
            List<String> userAdds = filter.addLabelIds().stream().filter(userLabels::containsKey).toList();
            if (userAdds.isEmpty()) {
                continue;
            }
            Template template = new Template(filter.addLabelIds(), filter.removeLabelIds(), filter.forward(),
                    filter.from());
            for (String labelId : userAdds) {
                labelNames.put(labelId, userLabels.get(labelId));
                actionCounts.computeIfAbsent(labelId, k -> new HashMap<>())
                        .merge(new Template(template.addLabelIds(), template.removeLabelIds(), template.forward(), null),
                                1, Integer::sum);
            }
            List<String> senders = sendersOnly(filter);
            if (senders == null) {
                continue;
            }
            for (String token : senders) {
                for (String labelId : userAdds) {
                    addSenderToken(token, labelId, FILTER_WEIGHT, template);
                }
            }
        }
        actionCounts.forEach((labelId, counts) -> labelTemplate.put(labelId,
                counts.entrySet().stream().max(Map.Entry.comparingByValue()).orElseThrow().getKey()));
    }

    /** Records a filter the sorter itself just made, so the rest of the pass knows about it. */
    void addMadeFilter(String from, String labelId, String labelName, Template template) {
        labelNames.putIfAbsent(labelId, labelName);
        allLabels.putIfAbsent(labelId, labelName);
        labelTemplate.putIfAbsent(labelId, new Template(template.addLabelIds(), template.removeLabelIds(),
                template.forward(), null));
        addSenderToken(from, labelId, FILTER_WEIGHT, template);
    }

    /**
     * Whether a label holds one company's mail (Banking/Southbank: southbank.example, maybe one other site) rather
     * than a topic many senders share (Travel/Flights). A new company never joins the former.
     */
    boolean oneSender(String labelId) {
        Set<String> sites = labelSites.get(labelId);
        return sites != null && sites.size() <= 2;
    }

    /** The id of the user's label with this name, ignoring case, or null. */
    String labelIdNamed(String name) {
        return allLabels.entrySet().stream().filter(e -> e.getValue().equalsIgnoreCase(name))
                .map(Map.Entry::getKey).findFirst().orElse(null);
    }

    /** Whether some label nests under this one. */
    boolean hasChildren(String name) {
        String prefix = name.toLowerCase(Locale.ROOT) + "/";
        return allLabels.values().stream().anyMatch(n -> n.toLowerCase(Locale.ROOT).startsWith(prefix));
    }

    /** One message already under a label (or under none, for {@link #NONE}). */
    void addSample(String labelId, Sender sender, String subject) {
        samples++;
        if (!NONE.equals(labelId) && sender.isKnown()) {
            add(Level.ADDRESS, sender.address(), labelId, 1);
            labelSites.computeIfAbsent(labelId, k -> new HashSet<>()).add(sender.shared() ? sender.address() : sender.site());
            if (!sender.shared()) {
                add(Level.SITE, sender.site(), labelId, 1);
                add(Level.BRAND, sender.brand(), labelId, 1);
            }
        }
        docCounts.merge(labelId, 1, Integer::sum);
        Map<String, Integer> counts = tokenCounts.computeIfAbsent(labelId, k -> new HashMap<>());
        for (String token : tokens(sender, subject)) {
            counts.merge(token, 1, Integer::sum);
            tokenTotals.merge(labelId, 1, Integer::sum);
            vocabulary.add(token);
        }
    }

    private void addSenderToken(String token, String labelId, double weight, Template template) {
        String t = token.toLowerCase(Locale.ROOT).replaceFirst("^[*@]+", "");
        if (t.contains("@")) {
            Sender sender = Sender.parse(t);
            add(Level.ADDRESS, sender.address(), labelId, weight);
            filterAt.get(Level.ADDRESS).putIfAbsent(sender.address(), template);
            if (!sender.shared()) {
                addSite(sender.site(), labelId, weight, template);
            }
        } else if (t.contains(".")) {
            if (!Sender.SHARED_BRANDS.contains(Sender.brandOf(Sender.siteOf(t)))) {
                addSite(Sender.siteOf(t), labelId, weight, template);
            }
        } else if (t.length() >= 3 && !Sender.SHARED_BRANDS.contains(t)) {
            add(Level.BRAND, t, labelId, weight);
            filterAt.get(Level.BRAND).putIfAbsent(t, template);
        }
    }

    private void addSite(String site, String labelId, double weight, Template template) {
        add(Level.SITE, site, labelId, weight);
        filterAt.get(Level.SITE).putIfAbsent(site, template);
        String brand = Sender.brandOf(site);
        add(Level.BRAND, brand, labelId, weight);
        filterAt.get(Level.BRAND).putIfAbsent(brand, template);
    }

    private void add(Level level, String key, String labelId, double weight) {
        if (key == null || key.isBlank()) {
            return;
        }
        evidence.get(level).computeIfAbsent(key, k -> new HashMap<>()).merge(labelId, weight, Double::sum);
    }

    private static final Pattern FROM_IN_QUERY = Pattern.compile("(?i)from:\\s*(\\([^)]*\\)|\\{[^}]*}|\\S+)");
    private static final Pattern SENDER_TOKEN = Pattern.compile("[A-Za-z0-9._%+*@-]+");
    private static final Set<String> OPERATORS = Set.of("or", "and", "not");

    /**
     * The sender tokens of a filter that decides on the sender and nothing else, or null for any
     * filter with another condition: "from amazon.nl with 'invoice' in the subject" says nothing
     * about the rest of amazon.nl's mail.
     */
    static List<String> sendersOnly(Filter filter) {
        if (filter.to() != null || filter.subject() != null) {
            return null;
        }
        StringBuilder from = new StringBuilder(filter.from() == null ? "" : filter.from());
        if (filter.query() != null) {
            Matcher m = FROM_IN_QUERY.matcher(filter.query());
            String rest = m.replaceAll(" ").trim();
            if (!rest.isEmpty()) {
                return null;
            }
            m.reset();
            while (m.find()) {
                from.append(' ').append(m.group(1));
            }
        }
        List<String> tokens = new ArrayList<>();
        Matcher t = SENDER_TOKEN.matcher(from);
        while (t.find()) {
            String token = t.group();
            if (!OPERATORS.contains(token.toLowerCase(Locale.ROOT)) && !token.startsWith("-")) {
                tokens.add(token);
            }
        }
        return tokens.isEmpty() ? null : tokens;
    }

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]{3,25}");

    /** The words the word reader looks at: display name and subject, plus the sender's site. */
    static Set<String> tokens(Sender sender, String subject) {
        Set<String> tokens = new HashSet<>();
        Matcher m = WORD.matcher((sender.name() + " " + (subject == null ? "" : subject)).toLowerCase(Locale.ROOT));
        while (m.find()) {
            String word = m.group();
            if (!word.chars().allMatch(Character::isDigit)) {
                tokens.add("w:" + word);
            }
        }
        if (!sender.site().isEmpty()) {
            tokens.add("s:" + sender.site());
            tokens.add("b:" + sender.brand());
        }
        return tokens;
    }
}
