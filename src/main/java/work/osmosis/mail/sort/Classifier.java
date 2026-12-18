package work.osmosis.mail.sort;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import work.osmosis.mail.sort.Model.Level;
import work.osmosis.mail.sort.Model.Template;

/**
 * Decides which label a new message belongs under, and what filter to write for it.
 *
 * <p>Nothing is left without a label. Two ways of deciding:
 *
 * <ol>
 *   <li><b>By sender.</b> If the same address, the same site, or a sister site of the same brand is
 *       already filed somewhere by a filter, the message goes there. Only filters count: they are written
 *       down and stay put, so the same sender gets the same answer on any day (mail already under a label
 *       is a sample that changes with every new email, and decides nothing). This is the amazon.nl → amazon.de case, and it is by far the most reliable signal.
 *       The most specific level that has any evidence decides; if that level is split between
 *       labels, the most common one gets this one address only.</li>
 *   <li><b>By asking Claude</b> ({@link LabelAdvisor}), for a sender nothing is known about. Claude
 *       knows what the company is, which the words in past mail never could: Shop is a shopping app,
 *       so Orders. Its answer is turned into a decision by {@link #fromAdvice}.</li>
 * </ol>
 *
 * <p>The filter covers the whole site (from:amazon.de) unless the sender is on a shared domain, or
 * the site's other senders are filed differently — then only the one address.
 *
 * <p>Many companies write both as an employer and as a service: a streaming service can send interview
 * invitations and subscription receipts from the same site. So when a label group holds job mail ({@link Guidance#jobs}),
 * job mail and other mail never vouch for each other: a job label's filter covers only the one address (or a
 * hiring-only domain), another label's site filter skips subjects about a job, and a site whose mail is of
 * both kinds, or of the other kind than this message, sends Claude this one address to judge.
 */
public class Classifier {

    /** The share of the evidence the winning label must hold at the deciding level. */
    static final double MIN_SHARE = 0.8;

    /** How much evidence each level needs before it decides anything. */
    static final Map<Level, Double> MIN_WEIGHT = Map.of(Level.ADDRESS, 1.0, Level.SITE, 1.0, Level.BRAND, 2.0);

    /** The method of a decision that waits for Claude. */
    static final String ASK = "ASK";

    /** Left by the rules for want of a rule, not by choice: Claude labels that one email, and the rules get fixed. */
    static final String GAP = "GAP";
    static final String ALONE = "ALONE";

    public enum Scope { SITE, ADDRESS }

    /**
     * Subject words of job mail. A site filter for anything but a job label skips subjects with any
     * of them, so that mail comes to the sorter to be judged on its own.
     */
    static final List<String> JOB_WORDS = List.of("interview", "application", "applied", "applying", "recruiter",
            "recruitment", "recruiting", "vacancy", "vacancies", "vacature", "sollicitatie", "candidate", "hiring",
            "careers", "job");

    /** Kept out of a site filter for a label that is not about jobs. */
    public static final String NOT_JOB_MAIL = "-subject:{" + String.join(" ", JOB_WORDS) + "}";

    /**
     * Job mail by its subject or sender. Matches every subject {@link #NOT_JOB_MAIL} keeps out (each
     * word as the start of a word, where Gmail matches whole words), and more.
     */
    private static final Pattern JOB_MAIL = Pattern.compile("(?iU)\\b(?:" + String.join("|", JOB_WORDS)
            + "|appl(?:y|ication)|recruit|talent|opportunit|offer letter|job offer|assessment|developer|engineer"
            + "|onboarding|position)");

    /** A domain whose mail is only about jobs: hiring.example.com, careers.example.com. */
    private static final Pattern HIRING_HOST = Pattern.compile(
            "(?i)(?:^|\\.)(?:hiring|careers?|jobs|recruit\\w*|talent)\\.");

    /**
     * @param file     whether to act
     * @param labelId  the chosen label, or when not acting the closest one (may be null); null with
     *                 {@code newLabel}
     * @param from     the filter's "from" criterion
     * @param newLabel the name of a label to create and file under, or null
     * @param query    words the mail must also contain, beside the sender, or null
     */
    public record Decision(boolean file, String labelId, String from, Scope scope, String method,
                           double confidence, String reason, Template template, String newLabel, String query) {

        public Decision(boolean file, String labelId, String from, Scope scope, String method,
                        double confidence, String reason, Template template, String newLabel) {
            this(file, labelId, from, scope, method, confidence, reason, template, newLabel, null);
        }

        static Decision leave(String closestLabelId, String reason) {
            return new Decision(false, closestLabelId, null, null, null, 0, reason, null, null);
        }

        /** Nothing in the rules says where this goes. Unlike {@link #leave}, the mail must not stay unlabelled. */
        static Decision gap(String reason) {
            return new Decision(false, null, null, null, GAP, 0, reason, null, null);
        }

        /** A person, who writes about anything: this email gets a label, and no rule is made. */
        static Decision alone(String reason) {
            return new Decision(false, null, null, null, ALONE, 0, reason, null, null);
        }

        public boolean isGap() {
            return GAP.equals(method);
        }

        public boolean isAlone() {
            return ALONE.equals(method);
        }
    }

    private final Model model;
    private final Set<String> blocked;
    private final Guidance guidance;

    /**
     * @param blocked  filter criteria the user has undone; never made again
     * @param guidance the job group and where personal mail goes
     */
    public Classifier(Model model, Set<String> blocked, Guidance guidance) {
        this.model = model;
        this.blocked = blocked;
        this.guidance = guidance;
    }

    public Decision decide(Sender sender, String subject) {
        return decide(sender, subject, List.of());
    }

    /** @param copied the message's Cc and Reply-To addresses */
    public Decision decide(Sender sender, String subject, List<String> copied) {
        if (!sender.isKnown()) {
            return Decision.gap("No sender address could be read.");
        }
        if (HiringPlatform.isOne(sender)) {
            return hiring(sender, subject, copied);
        }
        Decision application = ownJobMail(sender, subject);
        if (application != null) {
            return application;
        }

        // 1. By sender, most specific level first.
        // For a person, only a filter counts: a label on one old email says nothing about the next.
        Level[] levels = sender.personal() && !model.filterAt.get(Level.ADDRESS).containsKey(sender.address())
                ? new Level[0] : sender.shared() ? new Level[] {Level.ADDRESS} : Level.values();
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
            // Equal weights: the label whose name sorts first, every time (a map's own order is anyone's guess).
            Map.Entry<String, Double> top = weights.entrySet().stream()
                    .max(Map.Entry.<String, Double>comparingByValue().thenComparing(
                            e -> model.labelName(e.getKey()), java.util.Comparator.reverseOrder())).orElseThrow();
            double share = top.getValue() / total;
            String labelId = top.getKey();
            if (level != Level.ADDRESS) {
                String why = otherKind(weights, labelId, sender, subject);
                if (why != null) {
                    String from = sender.address();
                    if (blocked.contains(from)) {
                        return Decision.leave(labelId, "You undid the filter for " + from + " before.");
                    }
                    return new Decision(false, null, from, Scope.ADDRESS, ASK, 0, "Mail from " + describe(level, key)
                            + " " + why + "; Claude is asked about this address alone.", null, null);
                }
            }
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
            return shape(new Decision(true, labelId, from, scope, "SENDER", share,
                    reasonFor(level, key, sender, labelId, model.filterAt.get(level).get(key)), template, null), sender);
        }

        // 2. Nothing is known about this sender: Claude is asked, together with the pass's other new senders.
        Scope scope = sender.shared() ? Scope.ADDRESS : Scope.SITE;
        String from = scope == Scope.SITE ? sender.site() : sender.address();
        if (blocked.contains(from)) {
            return Decision.leave(null, "You undid the filter for " + from + " before.");
        }
        if (sender.personal()) {
            return Decision.alone("A person's own address, so no rule is made for it.");
        }
        return new Decision(false, null, from, scope, ASK, 0, "A new sender; Claude is asked where it belongs.", null, null);
    }

    /** What an undone filter is remembered by: its sender, and its words when it has any. */
    static String key(String from, String query) {
        return query == null ? from : from + " " + query;
    }

    /**
     * Mail from a hiring platform, filed by the company named in it: one filter per company, under
     * that company's label in the group the platform's mail already goes to (else the job group), made
     * if needed.
     */
    private Decision hiring(Sender sender, String subject, List<String> copied) {
        String site = sender.site();
        String company = HiringPlatform.company(sender, subject);
        if (company == null) {
            company = copiedCompany(sender, copied);
        }
        if (company == null) {
            return Decision.gap(site + " sends mail for many companies, and this message does not say which.");
        }
        String query = "\"" + company + "\"";
        if (blocked.contains(key(site, query))) {
            return Decision.leave(null, "You undid the filter for " + company + " mail from " + site + " before.");
        }
        String group = hiringGroup(site);
        if (group.isEmpty()) {
            return Decision.gap(site + " sends mail for many companies, and no label group is set for job mail.");
        }
        String prefix = group.toLowerCase(Locale.ROOT) + "/";
        String lower = company.toLowerCase(Locale.ROOT);
        // "Acme Studios" goes under an existing Jobs/Acme, "Black Mesa" under Jobs/The Black Mesa.
        String labelId = model.allLabels.entrySet().stream()
                .filter(e -> e.getValue().toLowerCase(Locale.ROOT).startsWith(prefix))
                .filter(e -> {
                    String leaf = e.getValue().substring(prefix.length()).toLowerCase(Locale.ROOT);
                    return lower.equals(leaf) || lower.startsWith(leaf + " ") || slug(lower).equals(slug(leaf))
                            || leaf.equals("the " + lower);
                })
                .map(Map.Entry::getKey).findFirst().orElse(null);
        String why = site + " sends mail for many companies; this one is from " + company + ".";
        if (labelId != null) {
            return new Decision(true, labelId, site, Scope.SITE, "HIRING", 1, why + " Goes under "
                    + model.allLabels.get(labelId) + ".", model.labelTemplate.get(labelId), null, query);
        }
        String name = group + "/" + company;
        return new Decision(true, null, site, Scope.SITE, "HIRING", 1, why + " Gets a new label: " + name + ".",
                siblingTemplate(name), name, query);
    }

    /**
     * HR systems write for an employer without naming it: a notice from an HR platform can carry the
     * employer only as an address in Cc, and be guessed into the label of another company on the same
     * platform. A copied address at a company that already has a label in the platform's group names
     * that company.
     */
    private String copiedCompany(Sender sender, List<String> copied) {
        String prefix = hiringGroup(sender.site()).toLowerCase(Locale.ROOT) + "/";
        for (String address : copied) {
            Sender other = Sender.parse("<" + address + ">");
            if (!other.isKnown() || other.shared() || other.site().equals(sender.site()) || HiringPlatform.isOne(other)) {
                continue;
            }
            String brand = slug(other.brand());
            for (String name : model.allLabels.values()) {
                if (name.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    String leaf = name.substring(prefix.length());
                    if (!leaf.contains("/") && slug(leaf).equals(brand)) {
                        return leaf;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Job mail from a company's own address, when that company already has a job label: careers@ and
     * the recruiter at bluesun.example go to Jobs/Blue Sun with the rest of that application.
     */
    private Decision ownJobMail(Sender sender, String subject) {
        if (!guidance.keepsJobsApart() || sender.shared() || !looksLikeJobMail(sender, subject)) {
            return null;
        }
        String brand = slug(sender.brand());
        return model.allLabels.entrySet().stream()
                .filter(e -> isJobs(e.getValue()) && e.getValue().contains("/"))
                .filter(e -> slug(e.getValue().substring(e.getValue().lastIndexOf('/') + 1)).equals(brand))
                .map(Map.Entry::getKey).findFirst()
                .map(labelId -> shape(new Decision(true, labelId, sender.site(), Scope.SITE, "HIRING", 1,
                        "A job email from " + sender.site() + ", which has its own label: "
                                + nameOf(labelId) + ".", model.labelTemplate.get(labelId), null), sender))
                .orElse(null);
    }

    /** A name as letters and digits only: "Blue Sun" and bluesun are the same company. */
    private static String slug(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    /** The group the platform's mail is mostly filed in (Jobs, from Jobs/Globex and Jobs/Initech), else the job group. */
    private String hiringGroup(String site) {
        Map<String, Double> weights = model.evidence.get(Level.SITE).getOrDefault(site, Map.of());
        Map<String, Double> groups = new java.util.HashMap<>();
        weights.forEach((labelId, w) -> {
            String name = model.allLabels.get(labelId);
            if (name != null && name.contains("/")) {
                groups.merge(name.substring(0, name.lastIndexOf('/')), w, Double::sum);
            }
        });
        return groups.entrySet().stream().max(Map.Entry.<String, Double>comparingByValue()
                .thenComparing(Map.Entry.comparingByKey(java.util.Comparator.reverseOrder()))).map(Map.Entry::getKey).orElse(guidance.jobs());
    }

    /**
     * Claude's answer as a decision: its existing label, or a new label to make. A personal mailbox
     * never gets a label of its own, and a new label whose name you already use somewhere (made by
     * hand) is that label.
     */
    public Decision fromAdvice(Decision asked, Sender sender, LabelAdvisor.Advice advice) {
        String from = asked.from();
        if (advice == null) {
            return Decision.gap("Claude gave no answer for this sender.");
        }
        String name = advice.label() != null ? advice.label() : advice.newLabel();
        if (name == null) {
            return Decision.gap("Claude named no label for this sender.");
        }
        name = name.replaceAll("\\s*/\\s*", "/").replaceAll("^/+|/+$", "").trim();
        String why = "Claude: " + (advice.why() == null ? "fits " + name : advice.why().replaceAll("[.\\s]+$", "")) + ".";
        String labelId = model.labelIdNamed(name);
        if (labelId == null && sender.shared()) {
            // A person, not a company: no label per person.
            name = guidance.personal();
            labelId = model.labelIdNamed(name);
        }
        if (labelId == null) {
            String leaf = name.substring(name.lastIndexOf('/') + 1);
            boolean jobs = isJobs(name);
            // Streaming/Globex is not Jobs/Globex: the same company, the other kind of mail.
            labelId = model.allLabels.entrySet().stream()
                    .filter(e -> e.getValue().substring(e.getValue().lastIndexOf('/') + 1).equalsIgnoreCase(leaf))
                    .filter(e -> isJobs(e.getValue()) == jobs)
                    .map(Map.Entry::getKey).findFirst().orElse(null);
        }
        if (labelId != null) {
            return shape(forCompany(new Decision(true, labelId, from, asked.scope(), "CLAUDE", 1, why + " Goes under "
                    + model.allLabels.get(labelId) + ".", model.labelTemplate.get(labelId), null), sender), sender);
        }
        return shape(forCompany(new Decision(true, null, from, asked.scope(), sender.shared() ? "OTHER" : "NEW_LABEL", 1,
                why + " Gets a new label: " + name + ".", siblingTemplate(name), name), sender), sender);
    }

    /**
     * A company's job label for a service that is not that company: an e-signature service sends one
     * employer's contract, a scheduling service books another's interviews. Such a service writes for
     * others too, so the filter takes only mail that names the company, the way a hiring platform's does.
     */
    private Decision forCompany(Decision d, Sender sender) {
        String name = d.labelId() != null ? nameOf(d.labelId()) : d.newLabel();
        if (!isJobs(name) || !name.contains("/") || d.query() != null) {
            return d;
        }
        String company = name.substring(name.lastIndexOf('/') + 1);
        String own = slug(company);
        String brand = slug(sender.brand());
        if (own.length() < 2 || own.equals("uncategorized") || brand.contains(own) || own.contains(brand)) {
            return d;
        }
        String query = "\"" + company + "\"";
        if (blocked.contains(key(d.from(), query))) {
            return Decision.leave(d.labelId(), "You undid the filter for " + company + " mail from " + d.from() + " before.");
        }
        return new Decision(true, d.labelId(), d.from(), d.scope(), d.method(), d.confidence(), d.reason()
                + " Only mail naming " + company + ": " + sender.site() + " writes for others too.",
                d.template(), d.newLabel(), query);
    }

    /** Whether a label is for job mail: the job group, or anything under it. */
    private boolean isJobs(String labelName) {
        return guidance.isJobs(labelName);
    }

    static boolean looksLikeJobMail(Sender sender, String subject) {
        return JOB_MAIL.matcher(subject == null ? "" : subject).find()
                || JOB_MAIL.matcher(sender.name() == null ? "" : sender.name()).find();
    }

    private String nameOf(String labelId) {
        return model.labelName(labelId);
    }

    /**
     * Why this site's mail cannot vouch for this message — it holds both job mail and other mail, or
     * the other kind than this one — or null when it can.
     */
    private String otherKind(Map<String, Double> weights, String labelId, Sender sender, String subject) {
        if (!guidance.keepsJobsApart()) {
            return null;
        }
        boolean jobs = isJobs(nameOf(labelId));
        if (weights.keySet().stream().anyMatch(id -> isJobs(nameOf(id)) != jobs)) {
            return "is about jobs and about other things";
        }
        if (jobs != looksLikeJobMail(sender, subject)) {
            return jobs ? "is about jobs, and this message does not look like it"
                    : "is filed under " + nameOf(labelId) + ", and this message looks like it is about a job";
        }
        return null;
    }

    /**
     * Keeps job mail and other mail apart in the filter: a job label gets only this address (or a
     * domain that only hires), any other label's site filter skips subjects about a job.
     */
    private Decision shape(Decision d, Sender sender) {
        if (!guidance.keepsJobsApart() || !d.file() || d.scope() != Scope.SITE || sender.shared() || d.query() != null) {
            return d;
        }
        String from;
        Scope scope;
        String query = null;
        String why;
        if (isJobs(d.labelId() != null ? nameOf(d.labelId()) : d.newLabel())) {
            if (sender.site().endsWith(".jobs")) {
                return d;
            }
            boolean hiringHost = HIRING_HOST.matcher(sender.domain()).find();
            from = hiringHost ? sender.domain() : sender.address();
            scope = hiringHost ? Scope.SITE : Scope.ADDRESS;
            why = hiringHost ? " Only " + from + ", which only hires."
                    : " Only this address: " + sender.site() + " may also send mail that is not about a job.";
        } else {
            from = d.from();
            scope = d.scope();
            query = NOT_JOB_MAIL;
            why = " Mail about a job is left out.";
        }
        if (blocked.contains(from) || blocked.contains(key(from, query))) {
            return Decision.leave(d.labelId(), "You undid the filter for " + from + " before.");
        }
        return new Decision(true, d.labelId(), from, scope, d.method(), d.confidence(), d.reason() + why,
                d.template(), d.newLabel(), query);
    }

    /**
     * The actions a new label's siblings usually have (Banking/* skip the inbox, say), without their
     * own label: a new Banking/Northbank is handled like Banking/Southbank.
     */
    private Template siblingTemplate(String name) {
        int slash = name.lastIndexOf('/');
        if (slash < 0) {
            return null;
        }
        String prefix = name.substring(0, slash + 1).toLowerCase(Locale.ROOT);
        return model.allLabels.entrySet().stream()
                .filter(e -> e.getValue().toLowerCase(Locale.ROOT).startsWith(prefix))
                .filter(e -> model.labelTemplate.get(e.getKey()) != null)
                .map(e -> Map.entry(e.getKey(), model.labelTemplate.get(e.getKey()))).findFirst()
                .map(e -> new Template(e.getValue().addLabelIds().stream().filter(id -> !id.equals(e.getKey())).toList(),
                        e.getValue().removeLabelIds(), null, null))
                .orElse(null);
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
        weights.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed()
                        .thenComparing(e -> model.labelName(e.getKey()))).limit(3)
                .forEach(e -> out.append(out.isEmpty() ? "" : ", ").append(model.labelName(e.getKey())));
        return out.toString();
    }
}
