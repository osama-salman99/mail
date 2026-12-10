package work.osmosis.mail.sort;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import work.osmosis.mail.domain.SeenMessage;
import work.osmosis.mail.domain.SeenMessageRepository;
import work.osmosis.mail.domain.SettingRepository;
import work.osmosis.mail.push.WebPush;

/**
 * When the rules leave an email unlabelled, tells the phone how many, so the rules can be fixed by
 * hand; the emails themselves are listed on the page, behind the login. Nothing is started and
 * nothing asks Claude: the sender and subject were written by strangers, and an earlier version that
 * handed them to a Claude Code session could be talked into running commands.
 *
 * <p>The notice goes straight to the Mail home-screen app once a phone has signed up there, and until then
 * to an ntfy topic if one is set. It holds only a count either way, since an ntfy topic can be read by anyone
 * who knows its name, and a notice that would name the signed-in Gmail account's owner is never sent.
 * Each email is counted once, and a ceiling per day keeps a flood of odd mail from buzzing the phone
 * all day: emails missed past it wait for the next notice.
 */
@Component
public class MissedMail {

    private static final Logger log = LoggerFactory.getLogger(MissedMail.class);

    /** The notices sent in the last day: epoch-seconds, newest last. */
    static final String NOTIFIED = "missed.notified";
    static final String TITLE = "Mail rules check";

    /** When the current run of failed Claude calls began, epoch-seconds; empty while Claude answers. */
    static final String CLAUDE_DOWN_SINCE = "claude.down-since";
    /** When the phone was told about that run; empty until it has been, so it is told once per run. */
    static final String CLAUDE_DOWN_TOLD = "claude.down-told";
    static final Duration CLAUDE_GRACE = Duration.ofHours(1);
    static final String CLAUDE_TITLE = "Mail can't reach Claude";
    static final String CLAUDE_TEXT = "Mail has had no answer from Claude for over an hour, so mail from new senders"
            + " waits unlabelled. It catches up by itself once Claude answers; an expired Claude sign-in is the usual cause.";

    /** The time; a test sets its own. */
    Clock clock = Clock.systemUTC();

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final SettingRepository settings;
    private final SeenMessageRepository seen;
    private final WebPush push;
    private final int perDay;
    private final String ntfyUrl;
    private final String publicUrl;

    /** Where the signed-in Gmail address is kept. */
    static final String ACCOUNT = "google.account";

    /**
     * @param ntfyUrl   an ntfy topic's address, or empty for none
     * @param publicUrl the app's own address, which an ntfy notice opens
     */
    public MissedMail(SettingRepository settings, SeenMessageRepository seen, WebPush push,
                      @Value("${mail.missed.per-day}") int perDay,
                      @Value("${mail.missed.ntfy-url:}") String ntfyUrl,
                      @Value("${mail.public-url:}") String publicUrl) {
        this.settings = settings;
        this.seen = seen;
        this.push = push;
        this.perDay = perDay;
        this.ntfyUrl = ntfyUrl == null ? "" : ntfyUrl.strip();
        this.publicUrl = publicUrl == null ? "" : publicUrl.strip();
    }

    /** Tells the phone about the missed emails not counted yet, unless the day's ceiling is reached; whether it did. */
    public synchronized boolean flush() {
        List<SeenMessage> waiting = seen.findByGapReasonIsNotNullAndReportedAtIsNull();
        if (waiting.isEmpty()) {
            return false;
        }
        Instant now = Instant.now();
        List<String> today = new ArrayList<>(settings.read(NOTIFIED).stream()
                .flatMap(v -> java.util.Arrays.stream(v.split(","))).map(String::strip)
                .filter(e -> sentAt(e).isAfter(now.minus(Duration.ofDays(1)))).toList());
        if (today.size() >= perDay) {
            log.info("Rules missed {} emails; {} notices today already, so they wait", waiting.size(), today.size());
            return false;
        }
        // Before sending: a notice that fails counts too, or every pass would try again.
        today.add(Long.toString(now.getEpochSecond()));
        settings.write(NOTIFIED, String.join(",", today));
        try {
            send(TITLE, message(waiting.size()));
        } catch (IOException e) {
            log.warn("Could not send the missed-mail notice: {}", e.getMessage());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        waiting.forEach(m -> m.setReportedAt(now));
        seen.saveAll(waiting);
        log.info("Rules missed {} emails; the phone was told", waiting.size());
        return true;
    }

    /**
     * A call to Claude failed. Once calls have failed for over an hour, the phone is told, once: the
     * next notice waits until Claude has answered again and then failed for another hour.
     */
    public synchronized void claudeFailed() {
        Instant now = clock.instant();
        Instant since = settings.read(CLAUDE_DOWN_SINCE).map(MissedMail::sentAt).orElse(null);
        if (since == null) {
            settings.write(CLAUDE_DOWN_SINCE, Long.toString(now.getEpochSecond()));
            return;
        }
        if (settings.read(CLAUDE_DOWN_TOLD).isPresent() || since.isAfter(now.minus(CLAUDE_GRACE))) {
            return;
        }
        // Before sending: a notice that fails counts too, or every pass would try again.
        settings.write(CLAUDE_DOWN_TOLD, Long.toString(now.getEpochSecond()));
        try {
            send(CLAUDE_TITLE, CLAUDE_TEXT);
            log.info("Claude has not answered since {}; the phone was told", since);
        } catch (IOException e) {
            log.warn("Could not send the Claude-unreachable notice: {}", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** A call to Claude got an answer: any run of failures is over. */
    public synchronized void claudeAnswered() {
        Optional<String> since = settings.read(CLAUDE_DOWN_SINCE);
        if (since.isEmpty() && settings.read(CLAUDE_DOWN_TOLD).isEmpty()) {
            return;
        }
        settings.write(CLAUDE_DOWN_SINCE, "");
        settings.write(CLAUDE_DOWN_TOLD, "");
        log.info("Claude answers again");
    }

    static String message(int count) {
        return (count == 1 ? "The rules missed 1 email" : "The rules missed " + count + " emails")
                + ". Claude labelled " + (count == 1 ? "it" : "them") + " alone; see Missed by the rules on the Mail page.";
    }

    private static Instant sentAt(String entry) {
        try {
            return Instant.ofEpochSecond(Long.parseLong(entry));
        } catch (NumberFormatException e) {
            return Instant.EPOCH;
        }
    }

    /**
     * Whether a text names the owner of the signed-in Gmail account: its address, or a part of the name
     * before the @ (jane and doe for jane.doe42@...), as a whole word.
     */
    static boolean namesAccount(String text, String account) {
        if (account == null || account.isBlank() || text == null) {
            return false;
        }
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        String address = account.strip().toLowerCase(java.util.Locale.ROOT);
        if (lower.contains(address)) {
            return true;
        }
        for (String part : address.replaceFirst("@.*$", "").split("[^\\p{L}]+")) {
            if (part.length() >= 3 && java.util.regex.Pattern.compile("(?U)\\b" + java.util.regex.Pattern.quote(part) + "\\b")
                    .matcher(lower).find()) {
                return true;
            }
        }
        return false;
    }

    /** To the home-screen app when a phone has signed up there; through ntfy only until one has. */
    void send(String title, String text) throws IOException, InterruptedException {
        String account = settings.read(ACCOUNT).orElse(null);
        if (namesAccount(title, account) || namesAccount(text, account)) {
            log.warn("A notice was not sent: it would have named the signed-in account");
            return;
        }
        if (!push.send(title, text, "/", "")) {
            ntfy(title, text);
        }
    }

    void ntfy(String title, String text) throws IOException, InterruptedException {
        if (ntfyUrl.isEmpty()) {
            log.info("No phone has signed up for notices and no ntfy topic is set, so this one is only logged: {}", title);
            return;
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(ntfyUrl)).timeout(Duration.ofSeconds(20))
                .header("Title", title).header("Tags", "wrench");
        if (!publicUrl.isEmpty()) {
            builder.header("Click", publicUrl);
        }
        HttpRequest request = builder.header("Content-Type", "text/plain; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(text)).build();
        HttpResponse<Void> response = http.send(request, HttpResponse.BodyHandlers.discarding());
        if (response.statusCode() / 100 != 2) {
            throw new IOException("ntfy answered " + response.statusCode());
        }
    }
}
