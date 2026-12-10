package work.osmosis.mail.sort;

import com.google.common.net.InternetDomainName;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Who a message is from, at the three levels the sorter reasons at.
 *
 * <ul>
 *   <li><b>address</b> — {@code orders@email.amazon.de}</li>
 *   <li><b>site</b> — the registrable domain, {@code amazon.de}: the part a company owns, with
 *       mail-sending subdomains folded in</li>
 *   <li><b>brand</b> — the site without its public suffix, {@code amazon}: what makes amazon.de
 *       and amazon.co.uk the same shop</li>
 * </ul>
 *
 * <p>A <b>shared</b> sender is one whose domain says nothing about who wrote the mail — a personal
 * mailbox at gmail.com, or a newsletter platform where every author shares one domain. For those
 * only the full address means anything, and a filter on the whole domain would be a disaster.
 *
 * @param name the display name, empty when there is none
 */
public record Sender(String address, String name, String domain, String site, String brand, boolean shared) {

    private static final Pattern ANGLE = Pattern.compile("<\\s*([^<>\\s]+@[^<>\\s]+)\\s*>");
    private static final Pattern BARE = Pattern.compile("([A-Za-z0-9._%+'=-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,})");

    /**
     * Brands of personal mailboxes: a person writes from here, about anything. Matched on the brand
     * so that every country's variant is covered (hotmail.nl, yahoo.co.uk, gmx.de).
     */
    static final Set<String> PERSONAL_BRANDS = Set.of(
            "gmail", "googlemail", "outlook", "hotmail", "live", "msn", "windowslive", "yahoo", "ymail",
            "icloud", "me", "mac", "aol", "gmx", "web", "proton", "protonmail", "pm", "tutanota", "tuta",
            "yandex", "zoho", "fastmail", "hey", "mail", "email", "inbox", "posteo", "mailbox", "seznam",
            // Dutch internet providers' mailboxes
            "ziggo", "kpnmail", "kpnplanet", "planet", "home", "xs4all", "hetnet", "chello", "upcmail",
            "quicknet", "telfort", "tele2", "zonnet", "casema", "online", "freeler", "solcon", "caiway",
            "kabelfoon", "zeelandnet", "delta", "onsbrabantnet", "versatel", "wanadoo");

    private static final Set<String> SHARED_SERVICES = Set.of(
            // platforms where many unrelated senders share one domain
            "substack", "beehiiv", "ghost", "buttondown", "googlegroups", "groups", "mailchimpapp",
            "convertkit", "kit", "medium", "patreon", "linktr", "sendinblue", "brevo", "mailerlite",
            // services that send receipts, bookings, tickets and signing requests for whichever
            // business uses them: a filter for stripe.com would file a room rental's receipt with a restaurant's
            "stripe", "shopifyemail", "shopify", "sjef", "paddle", "lightspeedhq", "moneybird", "mijnwefact",
            "zendesk", "freshdesk", "trustpilot", "trustpilotmail", "medallia", "acuityscheduling",
            "acuityscheduling-mail", "calendly", "cal", "mews",
            // booking pages for any business: one site books a lawyer and a hair salon alike
            "bookeo", "simplybook", "setmore", "youcanbook", "docusign", "zohosign", "signhost", "stiply",
            "zynyo");

    /** Brands whose domain is shared by unrelated people: personal mailboxes and shared services. */
    static final Set<String> SHARED_BRANDS = java.util.stream.Stream.of(PERSONAL_BRANDS, SHARED_SERVICES)
            .flatMap(Set::stream).collect(java.util.stream.Collectors.toUnmodifiableSet());

    public static Sender parse(String fromHeader) {
        String header = fromHeader == null ? "" : fromHeader.trim();
        String address;
        Matcher angle = ANGLE.matcher(header);
        Matcher bare = BARE.matcher(header);
        if (angle.find()) {
            address = angle.group(1);
        } else if (bare.find()) {
            address = bare.group(1);
        } else {
            address = "";
        }
        address = address.toLowerCase(Locale.ROOT);

        String name = header;
        int lt = header.indexOf('<');
        if (lt >= 0) {
            name = header.substring(0, lt);
        } else if (!address.isEmpty()) {
            name = "";
        }
        name = name.replaceAll("^[\\s\"']+|[\\s\"']+$", "").trim();

        String domain = address.contains("@") ? address.substring(address.lastIndexOf('@') + 1) : "";
        String site = siteOf(domain);
        String brand = brandOf(site);
        return new Sender(address, name, domain, site, brand, SHARED_BRANDS.contains(brand));
    }

    /** Whether this is someone's own mailbox, rather than a company or a service companies share. */
    public boolean personal() {
        return PERSONAL_BRANDS.contains(brand);
    }

    /** The registrable domain: {@code email.amazon.co.uk} becomes {@code amazon.co.uk}. */
    static String siteOf(String domain) {
        if (domain == null || domain.isBlank()) {
            return "";
        }
        try {
            InternetDomainName name = InternetDomainName.from(domain);
            if (name.isUnderPublicSuffix()) {
                return name.topPrivateDomain().toString();
            }
        } catch (IllegalArgumentException | IllegalStateException e) {
            // Not a well-formed domain; fall back to the whole thing below.
        }
        return domain;
    }

    /** The site without its public suffix: {@code amazon.co.uk} becomes {@code amazon}. */
    static String brandOf(String site) {
        if (site == null || site.isBlank()) {
            return "";
        }
        try {
            InternetDomainName name = InternetDomainName.from(site);
            if (name.isUnderPublicSuffix()) {
                return name.topPrivateDomain().parts().get(0);
            }
        } catch (IllegalArgumentException | IllegalStateException e) {
            // fall through
        }
        int dot = site.indexOf('.');
        return dot > 0 ? site.substring(0, dot) : site;
    }

    public boolean isKnown() {
        return !address.isEmpty();
    }
}
