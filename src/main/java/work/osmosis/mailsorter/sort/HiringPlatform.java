package work.osmosis.mailsorter.sort;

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

    /** Sites whose mail is written for whichever company is hiring. */
    static final Set<String> SITES = Set.of(
            "greenhouse-mail.io", "greenhouse.io", "lever.co", "ashbyhq.com", "myworkday.com",
            "smartrecruiters.com", "workablemail.com", "workable.com", "recruitee.com", "teamtailor.com",
            "teamtailor-mail.com", "personio.de", "bamboohr.com", "jobvite.com", "icims.com");

    /** The company in a subject, most telling shape first. */
    private static final List<Pattern> SUBJECT = List.of(
            // "Thank you for applying to Initech", "Security code for your application to Hooli",
            // "Thank you for your interest in Hooli", "... the Backend role at Umbrella"
            Pattern.compile("(?i)\\b(?:appl(?:y|ying|ied)|application|interest)\\s+(?:to|at|with|in)\\s+"
                    + "(?:the\\s+.+?\\s+(?:role|position|job)\\s+at\\s+)?(.+?)\\s*(?:[!.?,|]|\\s+for\\s+|\\s+-\\s+|$)"),
            // "Globex: Update on your job application for Software Engineer"
            Pattern.compile("^(.+?)\\s*(?::|\\s-)\\s+.*\\b(?:application|interview|candidate)", Pattern.CASE_INSENSITIVE),
            // "GDPR Notification from Acme Studios", "Your interview at Soylent"
            Pattern.compile("(?i)\\b(?:from|at)\\s+(.+?)\\s*[!.?]?$"));

    /** Display names that are the platform or a mailbox, not a company. */
    private static final Pattern NOT_A_COMPANY = Pattern.compile(
            "(?i).*\\b(?:no-?reply|notifications?|greenhouse|lever|ashby|workday|smartrecruiters|workable|recruitee|"
                    + "teamtailor|personio|bamboohr|jobvite|icims)\\b.*");

    private static final Pattern HIRING_SUFFIX = Pattern.compile(
            "(?i)\\s+(?:recruiting|recruitment|hiring(?:\\s+team)?|talent(?:\\s+acquisition)?|careers|jobs|hr)$");

    private HiringPlatform() { }

    static boolean isOne(Sender sender) {
        return SITES.contains(sender.site());
    }

    /** The company this message is about, or null when neither the subject nor the sender's name says. */
    static String company(Sender sender, String subject) {
        if (subject != null) {
            for (Pattern p : SUBJECT) {
                Matcher m = p.matcher(subject.trim());
                if (m.find()) {
                    String company = clean(m.group(1));
                    if (company != null) {
                        return company;
                    }
                }
            }
        }
        // Lever and Ashby put the company in the display name: "Initech <no-reply@hire.lever.co>".
        String name = sender.name();
        if (name != null && !name.isBlank() && !NOT_A_COMPANY.matcher(name).matches()) {
            return clean(HIRING_SUFFIX.matcher(name).replaceAll(""));
        }
        return null;
    }

    /** A plausible company name, or null: short, a few words, not a phrase out of a sentence. */
    static String clean(String raw) {
        String s = raw.replaceAll("^(?i)the\\s+", "").replaceAll("[\\s\"'!.?:,]+$", "").replaceAll("^[\\s\"']+", "").trim();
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
