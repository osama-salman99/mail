package work.osmosis.mail.sort;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hiring platforms that send for many companies at once: Greenhouse writes for Globex, Initech and
 * Hooli from the one address. Filing the address under one company files every other company's
 * mail there too, so this mail is filed by the company named in it instead.
 */
final class HiringPlatform {

    /**
     * Brands whose mail is written for whichever company is hiring. Matched on the brand, so that
     * every country's site is covered: iCIMS writes from icims.com and icims.eu alike.
     */
    static final Set<String> BRANDS = Set.of(
            "greenhouse-mail", "greenhouse", "lever", "ashbyhq", "myworkday", "workday", "smartrecruiters",
            "workablemail", "workable", "recruitee", "teamtailor", "teamtailor-mail", "personio", "bamboohr",
            "jobvite", "icims", "successfactors", "taleo", "jazzhr", "breezy", "homerun", "join", "hibob",
            // coding tests set for whichever company is hiring: "Globex via Codility <robot@codility.com>"
            "codility", "hackerrank", "hackerrankforwork", "codesignal", "testgorilla");

    /** The company in a subject, most telling shape first. */
    private static final List<Pattern> SUBJECT = List.of(
            // "Thank you for applying to Initech", "Security code for your application to Hooli",
            // "Your application to Vandelay was received",
            // "Thank you for your interest in Hooli", "... the Backend role at Umbrella"
            Pattern.compile("(?i)\\b(?:appl(?:y|ying|ied)|application|interest)\\s+(?:to|at|with|in)\\s+"
                    + "(?:the\\s+.+?\\s+(?:role|position|job)\\s+at\\s+)?(.+?)\\s*(?:[!.?,|]|\\s+for\\s+|\\s+-\\s+|\\s+(?:was|has|is)\\s+|$)"),
            // "Globex: Update on your job application for Software Engineer"
            Pattern.compile("^(.+?)\\s*(?::|\\s-)\\s+.*\\b(?:application|interview|candidate)", Pattern.CASE_INSENSITIVE),
            // "GDPR Notification from Acme Studios", "Your interview at Soylent"
            Pattern.compile("(?i)\\b(?:from|at)\\s+(.+?)\\s*[!.?]?$"),
            // "Your action needed: Wonka referral job link - Software Engineer"
            Pattern.compile("(?:^|:\\s+)(\\p{Lu}[\\w.&-]*(?:\\s\\p{Lu}[\\w.&-]*){0,2})\\s+"
                    + "(?i:referral|job|jobs|careers?|recruit\\w*|hiring|vacanc\\w*)\\b"));

    /** Display names that are the platform or a mailbox, not a company. */
    private static final Pattern NOT_A_COMPANY = Pattern.compile(
            "(?i).*\\b(?:no-?reply|notifications?|greenhouse|lever|ashby|workday|smartrecruiters|workable|recruitee|"
                    + "teamtailor|personio|bamboohr|jobvite|icims|codility|hackerrank|codesignal|testgorilla|"
                    + "bob|hibob)\\b.*");

    /** Workday writes as "Workday - BigCityTrains <trains@myworkday.com>". */
    private static final Pattern PLATFORM_THEN_COMPANY = Pattern.compile("(?i)^workday\\s+[-–|]\\s+(.+)$");

    private static final Pattern HIRING_SUFFIX = Pattern.compile(
            "(?i)\\s+(?:recruiting|recruitment|hiring(?:\\s+team)?|talent(?:\\s+acquisition)?|careers|jobs|hr)$");

    /** Addresses no one person writes from: no-reply@, support@, robot@. */
    private static final String SHARED_MAILBOX =
            "(?i)^(?:no-?reply|notifications?|do-?not-?reply|support|robot|team|hello|info)\\b.*";

    private HiringPlatform() { }

    static boolean isOne(Sender sender) {
        // Recruitee writes from recruitee-mail.com, recruitee-mailbox.com and recruitee-inbox.com alike.
        return BRANDS.contains(sender.brand())
                || BRANDS.contains(sender.brand().replaceFirst("-(?:mail|mails|mailbox|inbox|email)$", ""));
    }

    /** "Tyrell Recruitment Team", "Oscorp Hiring Team": the name says outright who is hiring. */
    private static final Pattern TEAM_NAME = Pattern.compile(
            "(?i)^(.+?)\\s+(?:recruitment|recruiting|hiring|talent(?:\\s+acquisition)?|careers)(?:\\s+team)?$");

    /** Recruitee writes as "Nakatomi/Java Developer": the company, a slash, the role. */
    private static final Pattern COMPANY_SLASH_ROLE = Pattern.compile("^([^/]+?)\\s*/\\s*\\S.*$");

    /** Words of a job title: "Contoso Software Engineer" is Contoso, "Backend Developer" no company at all. */
    private static final Set<String> TITLE_WORDS = Set.of("software", "backend", "back-end", "frontend", "front-end",
            "fullstack", "full-stack", "senior", "junior", "medior", "midlevel", "mid-level", "lead", "staff",
            "principal", "engineer", "developer", "java", "kotlin", "intern", "manager", "architect", "mts");

    /** What a subject opens with that is no company: "Reminder: Your upcoming interview". */
    private static final Set<String> NOT_A_NAME = Set.of("reminder", "update", "invitation", "invite", "confirmation",
            "important", "action required", "re", "fw", "fwd", "next steps", "interview", "application",
            "thank you", "thanks", "congratulations", "welcome", "security code", "new message", "urgent");

    /** The company this message is about, or null when neither the subject nor the sender's name says. */
    static String company(Sender sender, String subject) {
        // The sender's name first when it says it outright: an interview reminder headed "Reminder: Your
        // Upcoming Interview with Tyrell" reads as "Reminder" from the subject, but its sender is Tyrell's team.
        String said = sender.name() == null ? "" : sender.name();
        for (Pattern p : List.of(TEAM_NAME, COMPANY_SLASH_ROLE)) {
            Matcher m = p.matcher(said);
            if (m.matches()) {
                String company = clean(m.group(1));
                if (company != null && !NOT_A_COMPANY.matcher(company).matches()) {
                    return company;
                }
            }
        }
        if (subject != null) {
            for (Pattern p : SUBJECT) {
                Matcher m = p.matcher(subject.trim());
                if (m.find()) {
                    String company = notATitle(clean(m.group(1)));
                    if (company != null) {
                        return company;
                    }
                }
            }
        }
        // "Globex via Codility": the name says who the platform writes for, whatever the address.
        String via = sender.name() == null ? null : sender.name().replaceFirst("(?i)^(.+?)\\s+via\\s+.+$", "$1");
        if (via != null && !via.equals(sender.name())) {
            String company = clean(via);
            if (company != null && !NOT_A_COMPANY.matcher(company).matches()) {
                return company;
            }
        }
        Matcher named = PLATFORM_THEN_COMPANY.matcher(sender.name() == null ? "" : sender.name());
        if (named.matches()) {
            String company = clean(named.group(1));
            if (company != null) {
                return company;
            }
        }
        // Teamtailor writes as "Alex Morgan - Aperture <alex.morgan@aperture.teamtailor-mail.com>": the
        // name after the dash is the company when the platform's subdomain spells it too.
        String tail = sender.name() == null ? null : sender.name().replaceFirst("^.+?\\s+[-–|]\\s+(.+)$", "$1");
        if (tail != null && !tail.equals(sender.name()) && onSubdomain(sender, tail)) {
            String company = clean(tail);
            if (company != null) {
                return company;
            }
        }
        // Lever and Ashby put the company in the display name: "Initech <no-reply@hire.lever.co>", and
        // HackerRank does too: "Soylent <support@hackerrankforwork.com>". Only on a shared mailbox: from a
        // person's own address the name is the recruiter's. Homerun writes from the company's own name,
        // "Fabrikam <fabrikam@emails.homerun.co>": an address that spells the name is no person's either.
        String name = sender.name();
        boolean automatic = sender.address().matches(SHARED_MAILBOX) || spellsName(sender.address(), name);
        if (automatic && name != null && !name.isBlank() && !NOT_A_COMPANY.matcher(name).matches()) {
            return clean(HIRING_SUFFIX.matcher(name).replaceAll(""));
        }
        return null;
    }

    /**
     * A name read from a subject, with any job title cut off ("Contoso Software Engineer" is Contoso), or
     * null when it is all title or a word no company is called ("Reminder", "Backend Developer").
     */
    static String notATitle(String name) {
        if (name == null || NOT_A_NAME.contains(name.toLowerCase(Locale.ROOT))) {
            return null;
        }
        String[] words = name.split("\\s+");
        int keep = 0;
        while (keep < words.length && !TITLE_WORDS.contains(words[keep].toLowerCase(Locale.ROOT).replaceAll("[,;]+$", ""))) {
            keep++;
        }
        return keep == 0 ? null : clean(String.join(" ", java.util.Arrays.copyOf(words, keep)));
    }

    /** Whether the address before the @ is the name itself: fabrikam@ for "Fabrikam". */
    private static boolean spellsName(String address, String name) {
        if (name == null) {
            return false;
        }
        String slug = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        String local = address.toLowerCase(Locale.ROOT).replaceFirst("@.*$", "").replaceAll("[^a-z0-9]", "");
        return slug.length() >= 2 && slug.equals(local);
    }

    /** Whether a part of the domain in front of the platform's site is the name: aperture.teamtailor-mail.com. */
    private static boolean onSubdomain(Sender sender, String name) {
        String slug = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        if (slug.length() < 2 || !sender.domain().endsWith("." + sender.site())) {
            return false;
        }
        String sub = sender.domain().substring(0, sender.domain().length() - sender.site().length() - 1);
        for (String part : sub.split("\\.")) {
            if (part.replaceAll("[^a-z0-9]", "").equals(slug)) {
                return true;
            }
        }
        return false;
    }

    /** A plausible company name, or null: short, a few words, not a phrase out of a sentence. */
    static String clean(String raw) {
        String s = raw.replaceAll("^(?i)the\\s+", "").replaceAll("(?i)\\.(?:com|nl|io|co|eu|de|org|net)$", "").replaceAll("[\\s\"'!.?:,]+$", "").replaceAll("^[\\s\"']+", "").trim();
        if (s.length() < 2 || s.length() > 40 || s.split("\\s+").length > 4 || !Character.isLetterOrDigit(s.charAt(0))) {
            return null;
        }
        Set<String> words = Set.of("you", "your", "us", "our", "we", "this", "that", "it", "them", "a", "an");
        if (words.contains(s.toLowerCase(Locale.ROOT).split("\\s+")[0])) {
            return null;
        }
        return s;
    }

    /** A guess at the company's own site, for its colour: "Initech" → initech.com. */
    static String guessSite(String company) {
        String slug = company.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return slug.isEmpty() ? null : slug + ".com";
    }
}
