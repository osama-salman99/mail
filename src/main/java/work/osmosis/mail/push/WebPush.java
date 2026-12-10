package work.osmosis.mail.push;

import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import work.osmosis.mail.domain.PushSubscription;
import work.osmosis.mail.domain.PushSubscriptionRepository;
import work.osmosis.mail.domain.Setting;
import work.osmosis.mail.domain.SettingRepository;

/**
 * Notifications straight to the home-screen app, through the phone's own push service (Apple's, for an iPhone),
 * with no app in between. The standard Web Push protocol with only the JDK: each message is encrypted for the
 * phone (RFC 8291), so the push service carries it without being able to read it, and signed with this
 * service's key (VAPID, RFC 8292), which the phone checks against the key it signed up with.
 * The key pair is made on first use and kept in the settings, next to the subscriptions it belongs to.
 */
@Component
public class WebPush {

    private static final Logger log = LoggerFactory.getLogger(WebPush.class);

    static final String KEY_PRIVATE = "vapid-private";
    static final String KEY_PUBLIC = "vapid-public";
    /** Only the push services of real phones and browsers: the server posts to whatever address is stored. */
    static final Set<String> PUSH_HOSTS = Set.of(".push.apple.com", ".googleapis.com", ".mozilla.com", ".notify.windows.com");

    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder UNB64 = Base64.getUrlDecoder();

    private final SettingRepository settings;
    private final PushSubscriptionRepository subscriptions;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final SecureRandom random = new SecureRandom();
    /** Who the push services may contact about this sender: the app's own address. */
    private final String contact;

    public WebPush(SettingRepository settings, PushSubscriptionRepository subscriptions,
                   @Value("${mail.public-url}") String contact) {
        this.settings = settings;
        this.subscriptions = subscriptions;
        this.contact = contact;
    }

    /** The public half of the signing key, as the page hands it to the phone when it signs up. */
    @Transactional
    public synchronized String publicKey() {
        return settings.findById(KEY_PUBLIC).map(Setting::getValue).orElseGet(() -> {
            try {
                KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
                g.initialize(new ECGenParameterSpec("secp256r1"));
                KeyPair pair = g.generateKeyPair();
                String pub = B64.encodeToString(raw((ECPublicKey) pair.getPublic()));
                settings.save(new Setting(KEY_PRIVATE, B64.encodeToString(pair.getPrivate().getEncoded())));
                settings.save(new Setting(KEY_PUBLIC, pub));
                return pub;
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    /** False when the address is not a push service's, so nothing is stored that the server would post to blindly. */
    public static boolean isPushService(String endpoint) {
        try {
            URI u = URI.create(endpoint);
            String host = u.getHost();
            return "https".equals(u.getScheme()) && host != null && PUSH_HOSTS.stream().anyMatch(host::endsWith);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Sends to every phone that signed up. True when at least one push service took it. Never throws: a lost
     * notification must not stop the next one. A phone the push service no longer knows is forgotten.
     */
    @Transactional
    public boolean send(String title, String body, String url, String tag) {
        List<PushSubscription> all = subscriptions.findAll();
        if (all.isEmpty()) {
            return false;
        }
        byte[] payload = payload(title, body, url, tag);
        boolean any = false;
        for (PushSubscription s : all) {
            any |= sendTo(s, payload);
        }
        return any;
    }

    /** Sends to one phone, as it signs up: proves the whole path works there and then. */
    @Transactional
    public boolean sendTo(PushSubscription s, String title, String body, String url, String tag) {
        return sendTo(s, payload(title, body, url, tag));
    }

    /** What the page's service worker reads to draw the notification. */
    private byte[] payload(String title, String body, String url, String tag) {
        return json.writeValueAsBytes(Map.of("title", title, "body", body, "url", url, "tag", tag));
    }

    private boolean sendTo(PushSubscription s, byte[] payload) {
        try {
            URI endpoint = URI.create(s.getEndpoint());
            HttpRequest req = HttpRequest.newBuilder(endpoint)
                    .timeout(Duration.ofSeconds(10))
                    .header("Authorization", vapid(endpoint))
                    .header("Content-Encoding", "aes128gcm")
                    .header("Content-Type", "application/octet-stream")
                    // A day: a phone that is off overnight still gets it in the morning.
                    .header("TTL", "86400")
                    .header("Urgency", "normal")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(encrypt(payload, UNB64.decode(s.getP256dh()), UNB64.decode(s.getAuth()))))
                    .build();
            int status = http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status == 404 || status == 410) {
                log.info("push service no longer knows a phone ({}); forgetting it", status);
                subscriptions.delete(s);
                return false;
            }
            if (status / 100 != 2) {
                log.warn("push service answered {} for {}", status, endpoint.getHost());
                return false;
            }
            return true;
        } catch (Exception e) {
            log.warn("push send failed: {}", e.toString());
            return false;
        }
    }

    /** The Authorization header: a short-lived token for this push service, signed with this service's key. */
    String vapid(URI endpoint) throws GeneralSecurityException {
        String audience = endpoint.getScheme() + "://" + endpoint.getHost();
        long exp = Instant.now().plus(Duration.ofHours(12)).getEpochSecond();
        String header = B64.encodeToString("{\"typ\":\"JWT\",\"alg\":\"ES256\"}".getBytes(StandardCharsets.UTF_8));
        String claims = B64.encodeToString(("{\"aud\":\"" + audience + "\",\"exp\":" + exp + ",\"sub\":\"" + contact + "\"}")
                .getBytes(StandardCharsets.UTF_8));
        String publicKey = publicKey();
        PrivateKey key = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(UNB64.decode(
                settings.findById(KEY_PRIVATE).orElseThrow().getValue())));
        // P1363 is the plain 64-byte r||s a JWT wants, not the DER the JDK gives by default.
        Signature sig = Signature.getInstance("SHA256withECDSAinP1363Format");
        sig.initSign(key);
        sig.update((header + "." + claims).getBytes(StandardCharsets.US_ASCII));
        return "vapid t=" + header + "." + claims + "." + B64.encodeToString(sig.sign()) + ", k=" + publicKey;
    }

    /**
     * RFC 8291: one aes128gcm record readable only by the phone holding the private half of {@code uaPublic}
     * and the {@code authSecret}. A fresh key pair and salt for every message.
     */
    byte[] encrypt(byte[] plaintext, byte[] uaPublic, byte[] authSecret) throws GeneralSecurityException {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair as = g.generateKeyPair();
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        return encrypt(plaintext, uaPublic, authSecret, as, salt);
    }

    static byte[] encrypt(byte[] plaintext, byte[] uaPublic, byte[] authSecret, KeyPair as, byte[] salt) throws GeneralSecurityException {
        byte[] asPublic = raw((ECPublicKey) as.getPublic());
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(as.getPrivate());
        ka.doPhase(publicKey(uaPublic), true);
        byte[] ecdh = ka.generateSecret();

        byte[] keyInfo = concat("WebPush: info\0".getBytes(StandardCharsets.US_ASCII), uaPublic, asPublic);
        byte[] ikm = hkdf(authSecret, ecdh, keyInfo, 32);
        byte[] cek = hkdf(salt, ikm, "Content-Encoding: aes128gcm\0".getBytes(StandardCharsets.US_ASCII), 16);
        byte[] nonce = hkdf(salt, ikm, "Content-Encoding: nonce\0".getBytes(StandardCharsets.US_ASCII), 12);

        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(128, nonce));
        // 0x02 marks the last (and only) record.
        byte[] sealed = c.doFinal(concat(plaintext, new byte[] {2}));

        return ByteBuffer.allocate(16 + 4 + 1 + asPublic.length + sealed.length)
                .put(salt).putInt(4096).put((byte) asPublic.length).put(asPublic).put(sealed).array();
    }

    /** HKDF-SHA256 for outputs of one block, which is all this needs. */
    static byte[] hkdf(byte[] salt, byte[] ikm, byte[] info, int length) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(salt, "HmacSHA256"));
        byte[] prk = mac.doFinal(ikm);
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        mac.update(info);
        mac.update((byte) 1);
        return java.util.Arrays.copyOf(mac.doFinal(), length);
    }

    /** A P-256 public key as the 65 bytes the web uses: 0x04, then x and y. */
    static byte[] raw(ECPublicKey key) {
        ECPoint w = key.getW();
        return concat(new byte[] {4}, fixed(w.getAffineX()), fixed(w.getAffineY()));
    }

    static ECPublicKey publicKey(byte[] raw) throws GeneralSecurityException {
        if (raw.length != 65 || raw[0] != 4) {
            throw new GeneralSecurityException("not an uncompressed P-256 key");
        }
        AlgorithmParameters p = AlgorithmParameters.getInstance("EC");
        p.init(new ECGenParameterSpec("secp256r1"));
        ECParameterSpec spec = p.getParameterSpec(ECParameterSpec.class);
        ECPoint point = new ECPoint(new BigInteger(1, java.util.Arrays.copyOfRange(raw, 1, 33)),
                new BigInteger(1, java.util.Arrays.copyOfRange(raw, 33, 65)));
        return (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(point, spec));
    }

    private static byte[] fixed(BigInteger n) {
        byte[] b = n.toByteArray();
        byte[] out = new byte[32];
        int len = Math.min(b.length, 32);
        System.arraycopy(b, b.length - len, out, 32 - len, len);
        return out;
    }

    private static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) {
            n += p.length;
        }
        ByteBuffer b = ByteBuffer.allocate(n);
        for (byte[] p : parts) {
            b.put(p);
        }
        return b.array();
    }
}
