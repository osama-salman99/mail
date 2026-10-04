package work.osmosis.mailsorter.sort;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import work.osmosis.mailsorter.sort.Model.Level;
import work.osmosis.mailsorter.sort.Model.Template;

/**
 * Decides which label a new message belongs under, and what filter to write for it.
 *
 * <p>Two ways of deciding, tried in order:
 *
 * <ol>
 *   <li><b>By sender.</b> If the same address, the same site, or a sister site of the same brand is
 *       already filed somewhere — by a filter or by mail already under a label — the message goes
 *       there. This is the amazon.nl → amazon.de case, and it is by far the most reliable signal.
 *       The most specific level that has any evidence decides; if that level is split between
 *       labels the message is left alone rather than guessed at.</li>
 *   <li><b>By its words.</b> A naive Bayes reader over the sender's name, the subject and the site,
 *       trained on the same samples plus a set of mail that has no label at all. It acts only when it
 *       is very sure, and never for a personal mailbox (a friend at gmail.com is not an "Orders"
 *       sender just because they wrote "your package").</li>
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

    /** How many of the message's words the reader must have seen before, so it is not guessing blind. */
    static final int MIN_KNOWN_WORDS = 3;

    public enum Scope { SITE, ADDRESS }

    /**
     * @param file     whether to act
     * @param labelId  the chosen label, or when not acting the closest one (may be null)
     * @param from     the filter's "from" criterion
     */
    public record Decision(boolean file, String labelId, String from, Scope scope, String method,
                           double confidence, String reason, Template template) {

        static Decision leave(String closestLabelId, String reason) {
            return new Decision(false, closestLabelId, null, null, null, 0, reason, null);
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
        if (model.labelNames.isEmpty()) {
            return Decision.leave(null, "No filter files mail under a label yet, so there is nothing to choose from.");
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
                return Decision.leave(labelId, "Mail from " + describe(level, key)
                        + " is already split between labels (" + split(weights) + "), so no one label fits.");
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
                    reasonFor(level, key, sender, labelId, model.filterAt.get(level).get(key)), template);
        }

        // 2. By the words.
        if (sender.shared()) {
            return Decision.leave(null, sender.domain() + " is a personal or shared mailbox and this sender "
                    + "has never been filed, so it is left for you.");
        }
        Map<String, Double> posterior = wordPosterior(sender, subject);
        if (posterior == null) {
            return Decision.leave(null, "Nothing like this has been filed before.");
        }
        Map.Entry<String, Double> best = posterior.entrySet().stream()
                .max(Map.Entry.comparingByValue()).orElseThrow();
        if (Model.NONE.equals(best.getKey())) {
            String closest = posterior.entrySet().stream().filter(e -> !Model.NONE.equals(e.getKey()))
                    .max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
            return Decision.leave(closest, "It reads most like mail you leave unlabelled.");
        }
        if (best.getValue() < MIN_WORD_CONFIDENCE) {
            return Decision.leave(best.getKey(), String.format("Closest is %s, but only %.0f%% sure.",
                    model.labelName(best.getKey()), best.getValue() * 100));
        }
        String from = sender.site();
        if (blocked.contains(from)) {
            return Decision.leave(best.getKey(), "You undid the filter for " + from + " before.");
        }
        return new Decision(true, best.getKey(), from, Scope.SITE, "WORDS", best.getValue(),
                String.format("New sender; its name and subject read like %s (%.0f%% sure).",
                        model.labelName(best.getKey()), best.getValue() * 100),
                model.labelTemplate.get(best.getKey()));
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
