package work.osmosis.mail.sort;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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
 * <p>The notice goes straight to the Mail home-screen app once a phone has signed up there, and to ntfy
 * until then. It holds only a count either way, since an ntfy topic can be read by anyone who knows its name.
 * Each email is counted once, and a ceiling per day keeps a flood of odd mail from buzzing the phone
 * all day: emails missed past it wait for the next notice.
 */
@Component
public class MissedMail {

    private static final Logger log = LoggerFactory.getLogger(MissedMail.class);

    /** The notices sent in the last day: epoch-seconds, newest last. */
    static final String NOTIFIED = "missed.notified";
    static final String TITLE = "Mail rules check";

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final SettingRepository settings;
    private final SeenMessageRepository seen;
    private final WebPush push;
    private final int perDay;
    private final String ntfyUrl;

    public MissedMail(SettingRepository settings, SeenMessageRepository seen, WebPush push,
                      @Value("${mail.missed.per-day}") int perDay,
                      @Value("${mail.missed.ntfy-url}") String ntfyUrl) {
        this.settings = settings;
        this.seen = seen;
        this.push = push;
        this.perDay = perDay;
        this.ntfyUrl = ntfyUrl;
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
            send(message(waiting.size()));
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

    /** To the home-screen app when a phone has signed up there; through ntfy only until one has. */
    void send(String text) throws IOException, InterruptedException {
        if (!push.send(TITLE, text, "/", "")) {
            ntfy(text);
        }
    }

    void ntfy(String text) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(ntfyUrl)).timeout(Duration.ofSeconds(20))
                .header("Title", TITLE).header("Tags", "wrench").header("Click", "https://mail.example.test")
                .header("Content-Type", "text/plain; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(text)).build();
        HttpResponse<Void> response = http.send(request, HttpResponse.BodyHandlers.discarding());
        if (response.statusCode() / 100 != 2) {
            throw new IOException("ntfy answered " + response.statusCode());
        }
    }
}
