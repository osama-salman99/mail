package work.osmosis.mail.sort;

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
import work.osmosis.mail.gmail.GmailClient.Filter;

/**
 * Everything learned about how the mailbox is organised: which labels filters file mail under,
 * which senders already belong to which label, and the words typical of each label.
 *
 * <p>Built from the existing filters, and added to as the sorter makes filters of its own. A sample of the
 * mail already under each label is kept too, only as examples for Claude. Not thread-safe; the sorter is its only user and runs
 * one pass at a time.
 */
public class Model {

    /** How much one filter counts for: a deliberate statement, "everything from amazon.nl is an order". */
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

    /** Per label, the sites its mail comes from: shown to Claude as examples of what the label holds. */
    final Map<String, Set<String>> labelSites = new HashMap<>();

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
        return allLabels.getOrDefault(labelId, labelId);
    }

    /**
     * Reads the existing filters: which labels they file under, and — for the ones that decide on the
     * sender alone — which senders, sites and brands already have a home.
     */
    void addFilters(List<Filter> filters, Map<String, String> userLabels) {
        allLabels.putAll(userLabels);
        Map<String, Map<Template, Integer>> actionCounts = new HashMap<>();
        // In the order of their ids, not the order Gmail happens to list them: the same filters, the same model.
        List<Filter> ordered = filters.stream()
                .sorted(java.util.Comparator.comparing(Filter::id, java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder()))).toList();
        for (Filter filter : ordered) {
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
                counts.entrySet().stream().max(Map.Entry.<Template, Integer>comparingByValue()
                        .thenComparing(e -> e.getKey().toString())).orElseThrow().getKey()));
    }

    /** Records a filter the sorter itself just made, so the rest of the pass knows about it. */
    void addMadeFilter(String from, String labelId, String labelName, Template template) {
        labelNames.putIfAbsent(labelId, labelName);
        allLabels.putIfAbsent(labelId, labelName);
        labelTemplate.putIfAbsent(labelId, new Template(template.addLabelIds(), template.removeLabelIds(),
                template.forward(), null));
        addSenderToken(from, labelId, FILTER_WEIGHT, template);
    }

    /** The id of the user's label with this name, ignoring case, or null. */
    String labelIdNamed(String name) {
        return allLabels.entrySet().stream().filter(e -> e.getValue().equalsIgnoreCase(name))
                .map(Map.Entry::getKey).findFirst().orElse(null);
    }

    /**
     * One message already under a label: an example of what the label holds, for Claude. It is no evidence for
     * a decision: which hundred messages get sampled changes from day to day, and a decision must not.
     */
    void addSample(String labelId, Sender sender) {
        samples++;
        if (sender.isKnown()) {
            labelSites.computeIfAbsent(labelId, k -> new HashSet<>()).add(sender.shared() ? sender.address() : sender.site());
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
    private static final Pattern NEGATED = Pattern.compile("(?<!\\S)-(?:\\w+:)?(?:\\{[^}]*}|\\([^)]*\\)|\"[^\"]*\"|\\S+)");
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
        // Leaving some mail out ("but not about a job") still says where the rest of it goes.
        String query = filter.query() == null ? null : NEGATED.matcher(filter.query()).replaceAll(" ");
        if (query != null) {
            Matcher m = FROM_IN_QUERY.matcher(query);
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
}
