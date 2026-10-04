package work.osmosis.mailsorter.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.time.Instant;

/**
 * The sender and subject of a message already read once while learning. They never change, so the
 * relearn every 12 hours only has to ask Gmail about mail it has not seen before.
 */
@Entity
public class KnownHeader {

    @Id
    private String gmailId;

    @Column(length = 1000)
    private String fromHeader;

    @Column(length = 1000)
    private String subject;

    private Instant receivedAt;

    protected KnownHeader() {
    }

    public KnownHeader(String gmailId, String fromHeader, String subject, Instant receivedAt) {
        this.gmailId = gmailId;
        this.fromHeader = fromHeader;
        this.subject = subject;
        this.receivedAt = receivedAt;
    }

    public String getGmailId() {
        return gmailId;
    }

    public String getFromHeader() {
        return fromHeader;
    }

    public String getSubject() {
        return subject;
    }

    public Instant getReceivedAt() {
        return receivedAt;
    }
}
