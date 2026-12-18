package work.osmosis.mail.gmail;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import com.google.common.util.concurrent.RateLimiter;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.springframework.stereotype.Component;

/**
 * The handful of Gmail API calls this service makes, over plain HTTPS.
 *
 * <p>Google's own Java client would pull in a large dependency tree for eight endpoints on a small
 * server where memory is the scarce thing, so this speaks the REST API directly.
 */
@Component
public class GmailClient {

    private static final String BASE = "https://gmail.googleapis.com/gmail/v1/users/me/";

    /** Gmail lists at most this many per page, and batchModify takes at most 1000 ids. */
    private static final int PAGE = 500;
    private static final int MODIFY_BATCH = 1000;

    private final GoogleAuth auth;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    /**
     * Gmail was seen to allow this Google project 6,000 "units" a minute for one account (not the 15,000 its
     * documentation gives), and every app that reads the same mailbox with the same project draws from it. Reading
     * or listing costs 5 units: 5 calls a second is 1,500 a minute, which leaves the rest for the others. At 20 a
     * second a long read used the whole allowance and the other apps were refused.
     */
    @SuppressWarnings("UnstableApiUsage")
    private final RateLimiter limiter = RateLimiter.create(5);

    /**
     * Fetches message headers side by side. One at a time, each call waits ~150 ms on Google, so a
     * relearn of a few thousand messages crawled; in parallel the rate limiter sets the pace.
     */
    private final ExecutorService fetchers = Executors.newFixedThreadPool(12, r -> {
        Thread t = new Thread(r, "gmail-fetch");
        t.setDaemon(true);
        return t;
    });

    public GmailClient(GoogleAuth auth, ObjectMapper json) {
        this.auth = auth;
        this.json = json;
    }

    /** A label; {@code background} and {@code text} are its colour in Gmail, null when it has none. */
    public record Label(String id, String name, String type, String background, String text) {
        public Label(String id, String name, String type) {
            this(id, name, type, null, null);
        }

        public boolean isUser() {
            return "user".equals(type);
        }
    }

    /** A Gmail filter, reduced to the parts this service reads. */
    public record Filter(String id, String from, String to, String subject, String query,
                         List<String> addLabelIds, List<String> removeLabelIds, String forward) {
    }

    /**
     * The headers of one message that the classifier reads; {@code copied} holds its Cc and Reply-To
     * addresses, which can name the company an HR system writes for.
     */
    public record Message(String id, List<String> labelIds, String from, String subject, Instant date,
                          List<String> copied) {
        public Message(String id, List<String> labelIds, String from, String subject, Instant date) {
            this(id, labelIds, from, subject, date, List.of());
        }
    }

    private static final java.util.regex.Pattern ADDRESS =
            java.util.regex.Pattern.compile("[A-Za-z0-9._%+'=-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");

    public String accountEmail() throws IOException, InterruptedException {
        return call("GET", "profile", null).path("emailAddress").asText();
    }

    /** Where the mailbox's change history stands now: the point to ask for changes since. */
    public String historyId() throws IOException, InterruptedException {
        return call("GET", "profile", null).path("historyId").asText();
    }

    /**
     * @param historyId where the history stands after these changes
     * @param newMail   whether any of them is mail that arrived, not mail sent or drafted
     */
    public record Changes(String historyId, boolean newMail) { }

    /**
     * What changed since {@code historyId}: a call of two quota units, cheap enough to make every few
     * seconds. Null when that point is too old for Gmail to answer from (it keeps about a week).
     */
    public Changes changesSince(String historyId) throws IOException, InterruptedException {
        String latest = historyId;
        boolean newMail = false;
        String pageToken = null;
        do {
            JsonNode page;
            try {
                page = call("GET", "history?historyTypes=messageAdded&maxResults=" + PAGE + "&startHistoryId="
                        + enc(historyId) + (pageToken == null ? "" : "&pageToken=" + enc(pageToken)), null);
            } catch (GmailException e) {
                if (e.status == 404) {
                    return null;
                }
                throw e;
            }
            newMail |= hasIncoming(page);
            latest = page.path("historyId").asText(latest);
            pageToken = text(page, "nextPageToken");
        } while (pageToken != null);
        return new Changes(latest, newMail);
    }

    /** Whether a page of history holds a message that arrived: not one of the user's own sent or drafted. */
    static boolean hasIncoming(JsonNode page) {
        for (JsonNode record : page.path("history")) {
            for (JsonNode added : record.path("messagesAdded")) {
                List<String> labels = strings(added.path("message").path("labelIds"));
                if (!labels.contains("SENT") && !labels.contains("DRAFT") && !labels.contains("CHAT")) {
                    return true;
                }
            }
        }
        return false;
    }

    public List<Label> labels() throws IOException, InterruptedException {
        List<Label> labels = new ArrayList<>();
        for (JsonNode node : call("GET", "labels", null).path("labels")) {
            labels.add(label(node));
        }
        return labels;
    }

    static Label label(JsonNode node) {
        JsonNode color = node.path("color");
        return new Label(node.path("id").asText(), node.path("name").asText(), node.path("type").asText(),
                text(color, "backgroundColor"), text(color, "textColor"));
    }

    public List<Filter> filters() throws IOException, InterruptedException {
        List<Filter> filters = new ArrayList<>();
        for (JsonNode node : call("GET", "settings/filters", null).path("filter")) {
            JsonNode criteria = node.path("criteria");
            JsonNode action = node.path("action");
            filters.add(new Filter(node.path("id").asText(),
                    text(criteria, "from"), text(criteria, "to"), text(criteria, "subject"),
                    text(criteria, "query"),
                    strings(action.path("addLabelIds")), strings(action.path("removeLabelIds")),
                    text(action, "forward")));
        }
        return filters;
    }

    /** Every filter as Gmail gives it: all its criteria and actions, for showing rather than sorting. */
    public List<JsonNode> rawFilters() throws IOException, InterruptedException {
        List<JsonNode> filters = new ArrayList<>();
        call("GET", "settings/filters", null).path("filter").forEach(filters::add);
        return filters;
    }

    /** Creates a filter on the sender alone and returns its id. */
    /** @param query words the mail must also contain, or null for the sender alone */
    public String createFilter(String from, String query, List<String> addLabelIds, List<String> removeLabelIds,
                               String forward) throws IOException, InterruptedException {
        ObjectNode body = json.createObjectNode();
        ObjectNode criteria = body.putObject("criteria").put("from", from);
        if (query != null) {
            criteria.put("query", query);
        }
        ObjectNode action = body.putObject("action");
        addLabelIds.forEach(action.putArray("addLabelIds")::add);
        if (!removeLabelIds.isEmpty()) {
            removeLabelIds.forEach(action.putArray("removeLabelIds")::add);
        }
        if (forward != null && !forward.isBlank()) {
            action.put("forward", forward);
        }
        return call("POST", "settings/filters", body).path("id").asText();
    }

    /** Creates a label shown in the label list and on messages; a slash in the name nests it. */
    /** @param background and {@code text}: a label colour from Gmail's palette, or null for none */
    public String createLabel(String name, String background, String text) throws IOException, InterruptedException {
        ObjectNode body = json.createObjectNode();
        body.put("name", name);
        body.put("labelListVisibility", "labelShow");
        body.put("messageListVisibility", "show");
        if (background != null) {
            body.putObject("color").put("backgroundColor", background).put("textColor", text);
            try {
                return call("POST", "labels", body).path("id").asText();
            } catch (GmailException e) {
                if (e.status != 400) {
                    throw e;
                }
                // A colour Gmail will not take: the label matters more than its colour.
                body.remove("color");
            }
        }
        return call("POST", "labels", body).path("id").asText();
    }

    public void deleteLabel(String id) throws IOException, InterruptedException {
        try {
            call("DELETE", "labels/" + enc(id), null);
        } catch (GmailException e) {
            if (e.status != 404) {
                throw e;
            }
        }
    }

    public void deleteFilter(String id) throws IOException, InterruptedException {
        try {
            call("DELETE", "settings/filters/" + enc(id), null);
        } catch (GmailException e) {
            // Already deleted by hand in Gmail: undo has nothing left to do for the filter itself.
            if (e.status != 404) {
                throw e;
            }
        }
    }

    /**
     * Ids of the messages matching a Gmail search, newest first, at most {@code max}.
     *
     * @param labelId when not null, only messages carrying this label
     */
    public List<String> search(String query, String labelId, int max) throws IOException, InterruptedException {
        List<String> ids = new ArrayList<>();
        String pageToken = null;
        do {
            StringBuilder path = new StringBuilder("messages?maxResults=").append(Math.min(PAGE, max - ids.size()));
            if (query != null && !query.isBlank()) {
                path.append("&q=").append(enc(query));
            }
            if (labelId != null) {
                path.append("&labelIds=").append(enc(labelId));
            }
            if (pageToken != null) {
                path.append("&pageToken=").append(enc(pageToken));
            }
            JsonNode page = call("GET", path.toString(), null);
            for (JsonNode m : page.path("messages")) {
                ids.add(m.path("id").asText());
            }
            pageToken = page.path("nextPageToken").asText(null);
        } while (pageToken != null && ids.size() < max);
        return ids;
    }

    public Message message(String id) throws IOException, InterruptedException {
        JsonNode node = call("GET", "messages/" + enc(id)
                + "?format=metadata&metadataHeaders=From&metadataHeaders=Subject"
                + "&metadataHeaders=Cc&metadataHeaders=Reply-To", null);
        String from = "";
        String subject = "";
        List<String> copied = new ArrayList<>();
        for (JsonNode header : node.path("payload").path("headers")) {
            String name = header.path("name").asText();
            if (name.equalsIgnoreCase("From")) {
                from = header.path("value").asText();
            } else if (name.equalsIgnoreCase("Subject")) {
                subject = header.path("value").asText();
            } else if (name.equalsIgnoreCase("Cc") || name.equalsIgnoreCase("Reply-To")) {
                java.util.regex.Matcher m = ADDRESS.matcher(header.path("value").asText());
                while (m.find()) {
                    copied.add(m.group());
                }
            }
        }
        return new Message(node.path("id").asText(), strings(node.path("labelIds")), from, subject,
                Instant.ofEpochMilli(node.path("internalDate").asLong(0)), List.copyOf(copied));
    }

    private static final java.util.regex.Pattern LINK_HOST =
            java.util.regex.Pattern.compile("https?://([A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+)");

    /**
     * The sites this message's links go to, hosts only (never paths, which can hold tokens), at most
     * {@code max}: a candidate-portal email can name its company nowhere but in a link to vandelay.careers.hibob.com.
     */
    public List<String> linkHosts(String id, int max) throws IOException, InterruptedException {
        JsonNode node = call("GET", "messages/" + enc(id) + "?format=full", null);
        java.util.LinkedHashSet<String> hosts = new java.util.LinkedHashSet<>();
        collectHosts(node.path("payload"), hosts);
        return hosts.stream().limit(max).toList();
    }

    static void collectHosts(JsonNode part, java.util.Set<String> hosts) {
        String data = part.path("body").path("data").asText("");
        if (!data.isEmpty() && part.path("mimeType").asText("").startsWith("text/")) {
            String text = new String(java.util.Base64.getUrlDecoder().decode(data.replaceAll("[^A-Za-z0-9_-]", "")),
                    java.nio.charset.StandardCharsets.UTF_8);
            java.util.regex.Matcher m = LINK_HOST.matcher(text);
            while (m.find()) {
                hosts.add(m.group(1).toLowerCase(java.util.Locale.ROOT));
            }
        }
        for (JsonNode child : part.path("parts")) {
            collectHosts(child, hosts);
        }
    }

    /** {@link #message} for many ids at once, fetched in parallel; the result keeps the ids' order. */
    public List<Message> messages(List<String> ids) throws IOException, InterruptedException {
        List<Future<Message>> futures = new ArrayList<>();
        for (String id : ids) {
            futures.add(fetchers.submit(() -> message(id)));
        }
        List<Message> out = new ArrayList<>();
        try {
            for (Future<Message> f : futures) {
                out.add(f.get());
            }
        } catch (ExecutionException e) {
            futures.forEach(f -> f.cancel(true));
            if (e.getCause() instanceof IOException io) {
                throw io;
            }
            if (e.getCause() instanceof RuntimeException re) {
                throw re;
            }
            throw new IOException(e.getCause());
        } catch (InterruptedException e) {
            futures.forEach(f -> f.cancel(true));
            throw e;
        }
        return out;
    }

    /** Adds and removes labels on many messages at once, in batches of a thousand. */
    public void modify(List<String> ids, Collection<String> add, Collection<String> remove)
            throws IOException, InterruptedException {
        for (int i = 0; i < ids.size(); i += MODIFY_BATCH) {
            ObjectNode body = json.createObjectNode();
            ArrayNode idArray = body.putArray("ids");
            ids.subList(i, Math.min(ids.size(), i + MODIFY_BATCH)).forEach(idArray::add);
            if (!add.isEmpty()) {
                add.forEach(body.putArray("addLabelIds")::add);
            }
            if (!remove.isEmpty()) {
                remove.forEach(body.putArray("removeLabelIds")::add);
            }
            call("POST", "messages/batchModify", body);
        }
    }

    /**
     * Gmail says "slow down" in several ways: 429, or 403 with rateLimitExceeded, userRateLimitExceeded
     * or "Quota exceeded for quota metric ... per minute per user" (seen on the first relearn).
     */
    static boolean isRateLimited(int status, String body) {
        if (status == 429) {
            return true;
        }
        return status == 403 && body != null
                && (body.contains("ateLimitExceeded") || body.contains("Quota exceeded") || body.contains("RATE_LIMIT_EXCEEDED"));
    }

    private JsonNode call(String method, String path, JsonNode body) throws IOException, InterruptedException {
        boolean refreshed = false;
        long backoffMs = 2000;
        for (int attempt = 0; ; attempt++) {
            limiter.acquire();
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(BASE + path))
                    .timeout(Duration.ofSeconds(60))
                    .header("Authorization", "Bearer " + auth.accessToken());
            if (body != null) {
                request.header("Content-Type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
            } else {
                request.method(method, HttpRequest.BodyPublishers.noBody());
            }
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                return response.body().isBlank() ? json.createObjectNode() : json.readTree(response.body());
            }
            if (status == 401 && !refreshed) {
                auth.expireAccessToken();
                refreshed = true;
                continue;
            }
            if (isRateLimited(status, response.body()) && attempt < 6) {
                // Gmail's limit is per minute, so wait a good part of one: 15 s, 30 s, 60 s, ...
                Thread.sleep(Math.min(120_000, 15_000L << Math.min(attempt, 3)));
                continue;
            }
            if (status >= 500 && attempt < 4) {
                Thread.sleep(backoffMs);
                backoffMs *= 2;
                continue;
            }
            throw new GmailException(status, method + " " + path.replaceAll("\\?.*", "") + " -> " + status
                    + ": " + errorMessage(response.body()));
        }
    }

    private String errorMessage(String body) {
        try {
            return json.readTree(body).path("error").path("message").asText(body);
        } catch (JacksonException e) {
            return body.length() > 300 ? body.substring(0, 300) : body;
        }
    }

    private static String text(JsonNode node, String field) {
        return node.path(field).asText(null);
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asText()));
        return out;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** Gmail answered with an error that retrying will not fix. */
    public static class GmailException extends IOException {
        public final int status;

        GmailException(int status, String message) {
            super(message);
            this.status = status;
        }
    }
}
