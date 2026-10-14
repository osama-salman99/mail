package work.osmosis.mailsorter.web;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import work.osmosis.mailsorter.gmail.GmailClient;

/**
 * Every label with the rules that file mail under it, shaped for the Labels tab: each Gmail filter
 * becomes one row of conditions (from, subject, words, and what is left out) and its other actions.
 */
final class LabelRules {

    /** One condition: a key (from, to, subject, has, list…), whether it excludes, and its alternatives. */
    record Condition(String key, boolean not, List<String> values) { }

    /** One filter: all its conditions must hold. {@code sorter} when the sorter made it. */
    record Rule(List<Condition> when, List<String> also, boolean sorter) { }

    record LabelView(String id, String name, String background, String text, List<Rule> rules) { }

    private LabelRules() { }

    static List<LabelView> build(List<GmailClient.Label> labels, List<JsonNode> filters, Set<String> madeIds) {
        Map<String, GmailClient.Label> byId = new LinkedHashMap<>();
        labels.stream().filter(GmailClient.Label::isUser).forEach(l -> byId.put(l.id(), l));
        Map<String, List<Rule>> rules = new LinkedHashMap<>();
        for (JsonNode f : filters) {
            JsonNode criteria = f.path("criteria");
            JsonNode action = f.path("action");
            List<Condition> when = new ArrayList<>();
            for (String key : List.of("from", "to", "subject")) {
                if (criteria.hasNonNull(key)) {
                    when.add(new Condition(key, false, alternatives(criteria.get(key).asText())));
                }
            }
            if (criteria.hasNonNull("query")) {
                when.addAll(conditions(criteria.get("query").asText(), false));
            }
            if (criteria.hasNonNull("negatedQuery")) {
                when.addAll(conditions(criteria.get("negatedQuery").asText(), true));
            }
            if (criteria.path("hasAttachment").asBoolean(false)) {
                when.add(new Condition("has", false, List.of("attachment")));
            }
            List<String> adds = strings(action.path("addLabelIds"));
            List<String> removes = strings(action.path("removeLabelIds"));
            List<String> userAdds = adds.stream().filter(byId::containsKey).toList();
            for (String labelId : userAdds) {
                List<String> also = new ArrayList<>();
                if (removes.contains("INBOX")) { also.add("archive"); }
                if (removes.contains("UNREAD")) { also.add("read"); }
                if (adds.contains("STARRED")) { also.add("star"); }
                if (adds.contains("IMPORTANT")) { also.add("important"); }
                if (removes.contains("IMPORTANT")) { also.add("unimportant"); }
                if (adds.contains("TRASH")) { also.add("trash"); }
                if (removes.contains("SPAM")) { also.add("notspam"); }
                if (action.hasNonNull("forward")) { also.add("forward:" + action.get("forward").asText()); }
                userAdds.stream().filter(id -> !id.equals(labelId)).forEach(id -> also.add("label:" + byId.get(id).name()));
                rules.computeIfAbsent(labelId, k -> new ArrayList<>())
                        .add(new Rule(when, also, madeIds.contains(f.path("id").asText())));
            }
        }
        return byId.values().stream()
                .sorted(Comparator.comparing(GmailClient.Label::name, String.CASE_INSENSITIVE_ORDER))
                .map(l -> new LabelView(l.id(), l.name(), l.background(), l.text(),
                        merge(rules.getOrDefault(l.id(), List.of()))))
                .toList();
    }

    /** Filters on one thing alone (the sender, the recipient) with the same actions read as one row: any of these. */
    static List<Rule> merge(List<Rule> rules) {
        List<Rule> out = new ArrayList<>();
        Map<String, Integer> oneThingRow = new LinkedHashMap<>();
        for (Rule r : rules) {
            boolean oneThing = r.when().size() == 1;
            String sig = oneThing ? r.when().get(0).key() + r.when().get(0).not() + (r.sorter() ? "s" : "u") + r.also() : "";
            Integer at = oneThing ? oneThingRow.get(sig) : null;
            if (at == null) {
                if (oneThing) {
                    oneThingRow.put(sig, out.size());
                }
                out.add(r);
                continue;
            }
            Rule row = out.get(at);
            List<String> values = new ArrayList<>(row.when().get(0).values());
            r.when().get(0).values().stream().filter(v -> !values.contains(v)).forEach(values::add);
            Condition c = row.when().get(0);
            out.set(at, new Rule(List.of(new Condition(c.key(), c.not(), values)), row.also(), row.sorter()));
        }
        return out;
    }

    /**
     * A search query as conditions: {@code -subject:{a b} icims} is "not subject a or b" and "has
     * icims". Inside a negated query every term excludes.
     */
    static List<Condition> conditions(String query, boolean negated) {
        List<Condition> out = new ArrayList<>();
        for (String term : terms(query)) {
            boolean not = negated;
            if (term.startsWith("-")) {
                not = !not;
                term = term.substring(1);
            }
            int colon = term.indexOf(':');
            String key = "has";
            if (colon > 0 && term.substring(0, colon).matches("\\w+") && !term.startsWith("\"")) {
                key = term.substring(0, colon).toLowerCase(java.util.Locale.ROOT);
                term = term.substring(colon + 1);
            }
            List<String> values = alternatives(term);
            if (!values.isEmpty()) {
                out.add(new Condition(key, not, values));
            }
        }
        return out;
    }

    /** The alternatives in {@code a OR b}, {@code {a b}}, {@code (a | b)} or a single term. */
    static List<String> alternatives(String s) {
        s = s.strip();
        if ((s.startsWith("{") && s.endsWith("}")) || (s.startsWith("(") && s.endsWith(")"))) {
            s = s.substring(1, s.length() - 1);
        }
        return terms(s).stream().map(t -> t.replaceAll("^[({\"]+|[)}\"]+$", "")).filter(t -> !t.isBlank()).toList();
    }

    /** Top-level terms, keeping braces, brackets and quotes whole, without the OR between them. */
    static List<String> terms(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int depth = 0;
        boolean quoted = false;
        for (char c : s.toCharArray()) {
            if (c == '"') { quoted = !quoted; }
            else if (!quoted && (c == '{' || c == '(')) { depth++; }
            else if (!quoted && (c == '}' || c == ')')) { depth = Math.max(0, depth - 1); }
            if (Character.isWhitespace(c) && depth == 0 && !quoted) {
                flush(cur, out);
            } else {
                cur.append(c);
            }
        }
        flush(cur, out);
        return out;
    }

    private static void flush(StringBuilder cur, List<String> out) {
        String t = cur.toString();
        cur.setLength(0);
        if (!t.isEmpty() && !t.equals("OR") && !t.equals("|") && !t.equals("AND")) {
            out.add(t);
        }
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asText()));
        return out;
    }
}
