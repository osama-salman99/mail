package work.osmosis.mailsorter.sort;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import work.osmosis.mailsorter.sort.Model.Level;
import work.osmosis.mailsorter.sort.Model.Template;

/**
 * Decides which label a new message belongs under, and what filter to write for it.
 *
 * <p>Nothing is left without a label. Three ways of deciding, tried in order:
 *
 * <ol>
 *   <li><b>By sender.</b> If the same address, the same site, or a sister site of the same brand is
 *       already filed somewhere — by a filter or by mail already under a label — the message goes
 *       there. This is the amazon.nl → amazon.de case, and it is by far the most reliable signal.
 *       The most specific level that has any evidence decides; if that level is split between
 *       labels, the most common one gets this one address only.</li>
 *   <li><b>By its words.</b> A naive Bayes reader over the sender's name, the subject and the site,
 *       trained on the same samples. It picks an existing label only when it is very sure, never for
 *       one company's label (Northbank reads like Southbank, but is not Southbank), and never for a personal mailbox (a friend at gmail.com is not an "Orders" sender just because they
 *       wrote "your package").</li>
 *   <li><b>A label of its own.</b> Otherwise the sender gets a new label named after it, nested the
 *       way the user nests: beside the closest label (Banking/Southbank is closest, so Banking/Northbank),
 *       or under Miscellaneous when nothing is close. A personal mailbox does not get a label per
 *       person: it goes to the closest label when that is at least an even bet, else to Other.</li>
 * </ol>
 *
 * <p>The filter covers the whole site (from:amazon.de) unless the sender is on a shared domain, or
 * the site's other senders are filed differently — then only the one address.
 */
public class Classifier {

    /** The share of the evidence the winning label must hold at the deciding level. */
    static final double MIN_SHARE = 0.8;

    /** How much evidence each level needs before it decides anything. */
    static final Map<Level, Double> MIN_WEIGHT = Map.of(Level.ADDRESS, 1.0, Level.SITE, 1.0, Level.BRAND, 2.0);

    /** How sure the word reader must be. Naive Bayes is overconfident by nature, hence so high. */
    static final double MIN_WORD_CONFIDENCE = 0.97;

    /** How sure the reader must be of the closest label before a new label nests beside it. */
    static final double MIN_NEIGHBOUR_CONFIDENCE = 0.5;

    /** Where a new label goes when nothing is close, and where personal mail goes. */
    static final String CATCH_ALL_PARENT = "Miscellaneous";
    static final String PERSONAL_LABEL = "Other";

    /** How many of the message's words the reader must have seen before, so it is not guessing blind. */
    static final int MIN_KNOWN_WORDS = 3;

    public enum Scope { SITE, ADDRESS }

    /**
     * @param file     whether to act
     * @param labelId  the chosen label, or when not acting the closest one (may be null); null with
     *                 {@code newLabel}
     * @param from     the filter's "from" criterion
     * @param newLabel the name of a label to create and file under, or null
     */
    public record Decision(boolean file, String labelId, String from, Scope scope, String method,
                           double confidence, String reason, Template template, String newLabel) {

        static Decision leave(String closestLabelId, String reason) {
            return new Decision(false, closestLabelId, null, null, null, 0, reason, null, null);
        }
    }

    private final Model model;
    private final Set<String> blocked;

    /**
     * @param blocked filter criteria the user has undone; never made again
     */
    public Classifier(Model model, Set<String> blocked) {
        this.model = model;
        this.blocked = blocked;
    }

    public Decision decide(Sender sender, String subject) {
        if (!sender.isKnown()) {
            return Decision.leave(null, "No sender address could be read.");
        }

        // 1. By sender, most specific level first.
        Level[] levels = sender.shared() ? new Level[] {Level.ADDRESS} : Level.values();
        for (Level level : levels) {
            String key = keyAt(sender, level);
            Map<String, Double> weights = model.evidence.get(level).get(key);
            if (weights == null) {
                continue;
            }
            double total = weights.values().stream().mapToDouble(Double::doubleValue).sum();
            if (total < MIN_WEIGHT.get(level)) {
                continue;
            }
            Map.Entry<String, Double> top = weights.entrySet().stream()
                    .max(Map.Entry.comparingByValue()).orElseThrow();
            double share = top.getValue() / total;
            String labelId = top.getKey();
            if (share < MIN_SHARE) {
                // Split: the most common label, for this one address only, so the site's other
                // senders are not dragged along.
                String from = sender.address();
                if (blocked.contains(from)) {
                    return Decision.leave(labelId, "You undid the filter for " + from + " before.");
                }
                return new Decision(true, labelId, from, Scope.ADDRESS, "SENDER", share, "Mail from "
                        + describe(level, key) + " is split between labels (" + split(weights) + "); "
                        + model.labelName(labelId) + " is the most common, so this address goes there.",
                        model.labelTemplate.get(labelId), null);
            }
            Scope scope = scopeFor(sender, level, labelId);
            String from = scope == Scope.SITE ? sender.site() : sender.address();
            if (blocked.contains(from)) {
                return Decision.leave(labelId, "You undid the filter for " + from + " before.");
            }
            Template template = model.filterAt.get(level).get(key);
            if (template == null || !template.addLabelIds().contains(labelId)) {
                template = model.labelTemplate.get(labelId);
            }
            return new Decision(true, labelId, from, scope, "SENDER", share,
                    reasonFor(level, key, sender, labelId, model.filterAt.get(level).get(key)), template, null);
        }

        // 2. By the words, when very sure.
        Map<String, Double> posterior = wordPosterior(sender, subject);
        Map.Entry<String, Double> best = posterior == null ? null : posterior.entrySet().stream()
                .max(Map.Entry.comparingByValue()).orElse(null);
        // Mail that reads like Southbank's is still not Southbank's: a one-company label takes only its company.
        if (best != null && !sender.shared() && best.getValue() >= MIN_WORD_CONFIDENCE
                && !model.oneSender(best.getKey())) {
            String from = sender.site();
            if (blocked.contains(from)) {
                return Decision.leave(best.getKey(), "You undid the filter for " + from + " before.");
            }
            return new Decision(true, best.getKey(), from, Scope.SITE, "WORDS", best.getValue(),
                    String.format("New sender; its name and subject read like %s (%.0f%% sure).",
                            model.labelName(best.getKey()), best.getValue() * 100),
                    model.labelTemplate.get(best.getKey()), null);
        }
        Map.Entry<String, Double> near = best != null && best.getValue() >= MIN_NEIGHBOUR_CONFIDENCE ? best : null;

        // 3. Nothing fits well enough.
        if (sender.shared()) {
            return personal(sender, near);
        }
        // No one label is close, but a group of them may be: Northbank reads a little like Southbank, a
        // little like Eastbank and a little like Payco, which together is Banking.
        Map.Entry<String, Double> group = near == null && posterior != null ? closestGroup(posterior) : null;
        return ownLabel(sender, near, group);
    }

    /** A person on gmail.com and the like: the closest label for that one address, else Other. */
    private Decision personal(Sender sender, Map.Entry<String, Double> near) {
        String from = sender.address();
        String labelId = near != null ? near.getKey() : model.labelIdNamed(PERSONAL_LABEL);
        if (blocked.contains(from)) {
            return Decision.leave(labelId, "You undid the filter for " + from + " before.");
        }
        if (near != null) {
            return new Decision(true, labelId, from, Scope.ADDRESS, "WORDS", near.getValue(),
                    String.format("A personal mailbox not filed before; closest is %s (%.0f%% sure), "
                            + "so this address goes there.", model.labelName(labelId), near.getValue() * 100),
                    model.labelTemplate.get(labelId), null);
        }
        String reason = "A personal mailbox not filed before, and no label is close, so it goes under "
                + PERSONAL_LABEL + ".";
        return labelId != null
                ? new Decision(true, labelId, from, Scope.ADDRESS, "OTHER", 0, reason, model.labelTemplate.get(labelId), null)
                : new Decision(true, null, from, Scope.ADDRESS, "OTHER", 0, reason, null, PERSONAL_LABEL);
    }

    /**
     * A site nothing fits: a label named after it, beside the closest label or under Miscellaneous.
     * A label with that name already somewhere (made by hand, with no filter yet) is used instead.
     */
    private Decision ownLabel(Sender sender, Map.Entry<String, Double> near, Map.Entry<String, Double> group) {
        String from = sender.site();
        String name = displayName(sender);
        String nearName = near == null ? null : model.labelName(near.getKey());
        String parent;
        if (group != null) {
            parent = group.getKey();
        } else if (nearName != null && model.hasChildren(nearName)) {
            parent = nearName;
        } else if (nearName != null && nearName.lastIndexOf('/') > 0) {
            parent = nearName.substring(0, nearName.lastIndexOf('/'));
        } else {
            // Nothing close, or the closest is a top-level label of its own (Anthropic): no group
            // to join, so the catch-all one.
            String catchAll = model.labelIdNamed(CATCH_ALL_PARENT);
            parent = catchAll == null ? null : model.allLabels.get(catchAll);
        }
        String full = parent == null ? name : parent + "/" + name;
        String existing = model.labelIdNamed(full);
        if (existing == null) {
            existing = model.allLabels.entrySet().stream()
                    .filter(e -> e.getValue().substring(e.getValue().lastIndexOf('/') + 1).equalsIgnoreCase(name))
                    .map(Map.Entry::getKey).findFirst().orElse(null);
        }
        if (blocked.contains(from)) {
            return Decision.leave(existing, "You undid the filter for " + from + " before.");
        }
        String why = group != null
                ? String.format("No one label is close, but it reads like your %s labels (%.0f%% together)",
                        group.getKey(), group.getValue() * 100)
                : nearName == null
                ? "Nothing like it has been filed before"
                : String.format("Closest is %s, but only %.0f%% sure", nearName, near.getValue() * 100);
        if (existing != null) {
            String label = model.allLabels.get(existing);
            return new Decision(true, existing, from, Scope.SITE, "NAME", 0,
                    why + "; you already have a label " + label + ", so it goes there.",
                    model.labelTemplate.get(existing), null);
        }
        // Copy the closest label's actions (skip the inbox, say) when the new label sits beside it,
        // without its own label: the new one is added in its place.
        Template template = null;
        if (near != null && parent != null && !parent.equals(nearName)) {
            Template t = model.labelTemplate.get(near.getKey());
            if (t != null) {
                template = new Template(t.addLabelIds().stream().filter(id -> !id.equals(near.getKey())).toList(),
                        t.removeLabelIds(), null, null);
            }
        }
        return new Decision(true, null, from, Scope.SITE, "NEW_LABEL", near == null ? 0 : near.getValue(),
                why + ", so it gets a label of its own: " + full + ".", template, full);
    }

    /**
     * The group of labels (Banking, for Banking/Southbank, Banking/Eastbank…) that together hold at least
     * {@link #MIN_NEIGHBOUR_CONFIDENCE} of the word reader's belief, or null. The catch-all group
     * does not count: landing there is what happens anyway when nothing is close.
     */
    Map.Entry<String, Double> closestGroup(Map<String, Double> posterior) {
        Map<String, Double> groups = new HashMap<>();
        for (Map.Entry<String, Double> e : posterior.entrySet()) {
            String name = model.labelName(e.getKey());
            if (name == null) {
                continue;
            }
            int slash = name.lastIndexOf('/');
            String group = slash > 0 ? name.substring(0, slash) : model.hasChildren(name) ? name : null;
            if (group != null && !group.equalsIgnoreCase(CATCH_ALL_PARENT)) {
                groups.merge(group, e.getValue(), Double::sum);
            }
        }
        return groups.entrySet().stream().max(Map.Entry.comparingByValue())
                .filter(e -> e.getValue() >= MIN_NEIGHBOUR_CONFIDENCE).orElse(null);
    }

    /** How the sender writes its own name when the display name has it (Payco, not Payco). */
    static String displayName(Sender sender) {
        String brand = sender.brand();
        if (sender.name() != null) {
            for (String word : sender.name().split("[^\\p{L}\\p{N}-]+")) {
                if (word.equalsIgnoreCase(brand) && !word.equals(word.toLowerCase(Locale.ROOT))
                        && !word.equals(word.toUpperCase(Locale.ROOT))) {
                    return word;
                }
            }
        }
        return brand.isEmpty() ? sender.domain() : Character.toUpperCase(brand.charAt(0)) + brand.substring(1);
    }

    /**
     * A whole-site filter, unless the decision came from the exact address and the site's other mail
     * is filed elsewhere or split — then a site filter would drag those along with it.
     */
    private Scope scopeFor(Sender sender, Level decidedAt, String labelId) {
        if (sender.shared()) {
            return Scope.ADDRESS;
        }
        if (decidedAt == Level.ADDRESS) {
            Map<String, Double> site = model.evidence.get(Level.SITE).get(sender.site());
            if (site != null) {
                double total = site.values().stream().mapToDouble(Double::doubleValue).sum();
                if (site.getOrDefault(labelId, 0.0) / total < MIN_SHARE) {
                    return Scope.ADDRESS;
                }
            }
        }
        return Scope.SITE;
    }

    /** Naive Bayes over the message's words, or null when too few of them have been seen before. */
    Map<String, Double> wordPosterior(Sender sender, String subject) {
        Set<String> tokens = Model.tokens(sender, subject);
        long known = tokens.stream().filter(model.vocabulary::contains).count();
        if (known < MIN_KNOWN_WORDS || model.docCounts.isEmpty()) {
            return null;
        }
        int docs = model.docCounts.values().stream().mapToInt(Integer::intValue).sum();
        int vocab = model.vocabulary.size();
        Map<String, Double> logs = new HashMap<>();
        for (Map.Entry<String, Integer> cls : model.docCounts.entrySet()) {
            String c = cls.getKey();
            if (Model.NONE.equals(c)) {
                continue;
            }
            Map<String, Integer> counts = model.tokenCounts.getOrDefault(c, Map.of());
            double denominator = model.tokenTotals.getOrDefault(c, 0) + vocab;
            double log = Math.log((double) cls.getValue() / docs);
            for (String token : tokens) {
                if (model.vocabulary.contains(token)) {
                    log += Math.log((counts.getOrDefault(token, 0) + 1) / denominator);
                }
            }
            logs.put(c, log);
        }
        if (logs.isEmpty()) {
            return null;
        }
        double max = logs.values().stream().max(Comparator.naturalOrder()).orElseThrow();
        double sum = logs.values().stream().mapToDouble(l -> Math.exp(l - max)).sum();
        Map<String, Double> posterior = new HashMap<>();
        logs.forEach((c, l) -> posterior.put(c, Math.exp(l - max) / sum));
        return posterior;
    }

    private static String keyAt(Sender sender, Level level) {
        return switch (level) {
            case ADDRESS -> sender.address();
            case SITE -> sender.site();
            case BRAND -> sender.brand();
        };
    }

    private String reasonFor(Level level, String key, Sender sender, String labelId, Template filter) {
        String label = model.labelName(labelId);
        if (filter != null && filter.from() != null && filter.addLabelIds().contains(labelId)) {
            String filterFrom = filter.from().trim();
            if (level == Level.BRAND && !sender.site().equals(key)) {
                return "Your filter for " + filterFrom + " already files " + key + " mail under " + label + ".";
            }
            return "Your filter for " + filterFrom + " already files this sender under " + label + ".";
        }
        return switch (level) {
            case ADDRESS -> "You already filed mail from " + key + " under " + label + ".";
            case SITE -> "You already filed mail from " + key + " under " + label + ".";
            case BRAND -> "You already filed mail from other " + key + " sites under " + label + ".";
        };
    }

    private static String describe(Level level, String key) {
        return level == Level.BRAND ? "the " + key + " sites" : key;
    }

    private String split(Map<String, Double> weights) {
        StringBuilder out = new StringBuilder();
        weights.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed()).limit(3)
                .forEach(e -> out.append(out.isEmpty() ? "" : ", ").append(model.labelName(e.getKey())));
        return out.toString();
    }
}
