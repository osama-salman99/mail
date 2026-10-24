package work.osmosis.mail.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;

/** One phone that asked for Mail's notifications: where to send them, and the keys to encrypt them for it. */
@Entity
public class PushSubscription {

    // The push service's address for this phone; unique, so a phone that signs up again replaces itself.
    @Id
    @Column(length = 1000)
    private String endpoint;

    @Column(length = 200)
    private String p256dh;

    @Column(length = 100)
    private String auth;

    protected PushSubscription() {
    }

    public PushSubscription(String endpoint, String p256dh, String auth) {
        this.endpoint = endpoint;
        this.p256dh = p256dh;
        this.auth = auth;
    }

    public String getEndpoint() { return endpoint; }
    public String getP256dh() { return p256dh; }
    public String getAuth() { return auth; }
}
