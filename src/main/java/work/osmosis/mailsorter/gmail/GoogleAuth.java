package work.osmosis.mailsorter.gmail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import work.osmosis.mailsorter.domain.SettingRepository;

/**
 * The Gmail sign-in: Google's OAuth "web server" flow, done once from the page, after which a
 * refresh token is kept in the database and exchanged for a short-lived access token as needed.
 *
 * <p>Two scopes, and only these: {@code gmail.modify} to search mail and change its labels, and
 * {@code gmail.settings.basic} to create and delete filters. Neither can send mail or delete it.
 */
@Component
public class GoogleAuth {

    private static final Logger log = LoggerFactory.getLogger(GoogleAuth.class);

    static final String SCOPES = "https://www.googleapis.com/auth/gmail.modify "
            + "https://www.googleapis.com/auth/gmail.settings.basic";

    private static final String REFRESH_TOKEN = "google.refresh-token";
    private static final String ACCOUNT = "google.account";

    private final String clientId;
    private final String clientSecret;
    private final String redirectUri;
    private final SettingRepository settings;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private final SecureRandom random = new SecureRandom();

    /** Sign-in attempts in flight, keyed by their state value, so a callback can be matched to one. */
    private final Map<String, Instant> pendingStates = new ConcurrentHashMap<>();

    private volatile String accessToken;
    private volatile Instant accessTokenExpires = Instant.EPOCH;

    public GoogleAuth(@Value("${sorter.google.client-id}") String clientId,
                      @Value("${sorter.google.client-secret}") String clientSecret,
                      @Value("${sorter.google.redirect-uri}") String redirectUri,
                      SettingRepository settings, ObjectMapper json) {
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.redirectUri = redirectUri;
        this.settings = settings;
        this.json = json;
    }

    public boolean isConfigured() {
        return !clientId.isBlank() && !clientSecret.isBlank();
    }

    public boolean isConnected() {
        return settings.read(REFRESH_TOKEN).isPresent();
    }

    public Optional<String> account() {
        return settings.read(ACCOUNT);
    }

    public void rememberAccount(String email) {
        settings.write(ACCOUNT, email);
    }

    /** Where to send the browser to ask the user for access. */
    public String authorizationUrl() {
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        String state = HexFormat.of().formatHex(bytes);
        Instant now = Instant.now();
        pendingStates.values().removeIf(t -> t.isBefore(now.minus(Duration.ofMinutes(15))));
        pendingStates.put(state, now);
        return "https://accounts.google.com/o/oauth2/v2/auth?" + form(Map.of(
                "client_id", clientId,
                "redirect_uri", redirectUri,
                "response_type", "code",
                "scope", SCOPES,
                // offline + consent is what makes Google hand out a refresh token every time,
                // including when this account has granted access before.
                "access_type", "offline",
                "prompt", "consent",
                "state", state));
    }

    /** Finishes the sign-in Google redirected back from. Throws if the state is not one we issued. */
    public void finish(String state, String code) throws IOException, InterruptedException {
        if (state == null || pendingStates.remove(state) == null) {
            throw new IllegalStateException("This sign-in link has expired or was not started here. Try again.");
        }
        JsonNode token = tokenRequest(Map.of(
                "code", code,
                "client_id", clientId,
                "client_secret", clientSecret,
                "redirect_uri", redirectUri,
                "grant_type", "authorization_code"));
        String refresh = token.path("refresh_token").asText("");
        if (refresh.isBlank()) {
            throw new IllegalStateException("Google did not return a lasting sign-in. Remove the app's access "
                    + "at myaccount.google.com/permissions and connect again.");
        }
        String granted = token.path("scope").asText("");
        for (String scope : SCOPES.split(" ")) {
            if (!granted.contains(scope)) {
                throw new IllegalStateException("Not every permission was granted. Connect again and leave "
                        + "all the boxes ticked.");
            }
        }
        settings.write(REFRESH_TOKEN, refresh);
        useAccessToken(token);
        log.info("Gmail connected");
    }

    public void disconnect() {
        settings.write(REFRESH_TOKEN, "");
        accessToken = null;
        accessTokenExpires = Instant.EPOCH;
    }

    /** A current access token, refreshed when it is within a minute of expiring. */
    public synchronized String accessToken() throws IOException, InterruptedException {
        if (accessToken != null && Instant.now().isBefore(accessTokenExpires.minusSeconds(60))) {
            return accessToken;
        }
        String refresh = settings.read(REFRESH_TOKEN)
                .orElseThrow(() -> new NotConnectedException("Gmail is not connected"));
        JsonNode token;
        try {
            token = tokenRequest(Map.of(
                    "refresh_token", refresh,
                    "client_id", clientId,
                    "client_secret", clientSecret,
                    "grant_type", "refresh_token"));
        } catch (TokenRejectedException e) {
            // invalid_grant: the user removed access, or the Google app is still in "Testing" and the
            // token aged out after seven days. Either way the stored token is dead.
            if (e.getMessage().contains("invalid_grant")) {
                settings.write(REFRESH_TOKEN, "");
                throw new NotConnectedException("Google no longer accepts the saved sign-in: " + e.getMessage());
            }
            throw e;
        }
        useAccessToken(token);
        return accessToken;
    }

    /** Forgets the cached access token, so the next call refreshes it (after a 401). */
    synchronized void expireAccessToken() {
        accessTokenExpires = Instant.EPOCH;
    }

    private void useAccessToken(JsonNode token) {
        accessToken = token.path("access_token").asText();
        accessTokenExpires = Instant.now().plusSeconds(token.path("expires_in").asLong(3600));
    }

    private JsonNode tokenRequest(Map<String, String> fields) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("https://oauth2.googleapis.com/token"))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form(fields)))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        JsonNode body = json.readTree(response.body());
        if (response.statusCode() != 200) {
            throw new TokenRejectedException(body.path("error").asText("http " + response.statusCode())
                    + ": " + body.path("error_description").asText(""));
        }
        return body;
    }

    private static String form(Map<String, String> fields) {
        return fields.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                        + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }

    /** Google refused a token request. */
    static class TokenRejectedException extends IOException {
        TokenRejectedException(String message) {
            super(message);
        }
    }

    /** There is no usable sign-in; the page has to be used to connect Gmail again. */
    public static class NotConnectedException extends IllegalStateException {
        public NotConnectedException(String message) {
            super(message);
        }
    }
}
