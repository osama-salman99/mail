package work.osmosis.mail.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.time.Instant;

/**
 * A new unlabelled message that has been looked at, and what was decided about it.
 *
 * <p>Kept so a message left alone is not reconsidered every five minutes, and so the page can show
 * what was left alone and why.
 */
@Entity
public class SeenMessage {

    @Id
    private String gmailId;

    @Column(length = 500)
    private String fromHeader;
    @Column(length = 500)
    private String subject;

    private Instant receivedAt;
    private Instant seenAt;

    /** FILED (a filter was made or reused), LABELLED (by Claude, this email only) or LEFT (no label fitted well enough). */
    private String outcome;

    @Column(length = 1000)
    private String note;

    /** The closest label, even when it was not close enough to act on. */
    private String guessLabel;

    private Long madeFilterId;

    /**
     * Why no rule could place it, once Claude has been asked about this one email: it is never asked
     * about again, and it is listed on the page as missed by the rules.
     */
    @Column(length = 500)
    private String gapReason;

    /** When the phone was told it was missed; null while it waits for a notice. */
    private Instant reportedAt;

    /**
     * When the owner looked at the label Mail put on it alone (kept it, or moved it); null while it waits under
     * "To check" on the page.
     */
    private Instant checkedAt;

    protected SeenMessage() {
    }

    public SeenMessage(String gmailId) {
        this.gmailId = gmailId;
    }

    public String getGmailId() { return gmailId; }
    public String getFromHeader() { return fromHeader; }
    public void setFromHeader(String v) { fromHeader = v; }
    public String getSubject() { return subject; }
    public void setSubject(String v) { subject = v; }
    public Instant getReceivedAt() { return receivedAt; }
    public void setReceivedAt(Instant v) { receivedAt = v; }
    public Instant getSeenAt() { return seenAt; }
    public void setSeenAt(Instant v) { seenAt = v; }
    public String getOutcome() { return outcome; }
    public void setOutcome(String v) { outcome = v; }
    public String getNote() { return note; }
    public void setNote(String v) { note = v; }
    public String getGuessLabel() { return guessLabel; }
    public void setGuessLabel(String v) { guessLabel = v; }
    public Long getMadeFilterId() { return madeFilterId; }
    public void setMadeFilterId(Long v) { madeFilterId = v; }
    public String getGapReason() { return gapReason; }
    public void setGapReason(String v) { gapReason = v; }
    public Instant getReportedAt() { return reportedAt; }
    public void setReportedAt(Instant v) { reportedAt = v; }
    public Instant getCheckedAt() { return checkedAt; }
    public void setCheckedAt(Instant v) { checkedAt = v; }

    /**
     * Whether it waits for the owner under "To check": labelled alone, or left for good because no label fitted,
     * and not looked at yet. Mail left only for now (Claude unreachable, the daily limit) is looked at again by Mail.
     */
    public boolean toCheck() {
        return checkedAt == null && ("LABELLED".equals(outcome) || ("LEFT".equals(outcome) && gapReason != null));
    }
}
