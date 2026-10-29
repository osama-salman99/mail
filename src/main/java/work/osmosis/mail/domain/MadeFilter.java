package work.osmosis.mail.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.time.Instant;

/**
 * A Gmail filter this service created, and everything needed to take it back.
 *
 * <p>Undo has to put the mailbox back as it was, so the record keeps not just the filter's id but
 * exactly which older messages were changed when it was applied to them — only those get the label
 * removed again, never a message that already carried it before the filter existed.
 */
@Entity
public class MadeFilter {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Gmail's id for the filter; what undo deletes. */
    private String gmailFilterId;

    private String labelId;
    private String labelName;

    /** The filter's "from" criterion: a domain such as {@code amazon.de}, or one full address. */
    private String criteriaFrom;

    /** Words the mail must also contain — the company, for a hiring platform's mail — or null. */
    private String criteriaQuery;

    /** SITE when the filter covers a whole domain, ADDRESS when only one sender. */
    private String scope;

    /** In words, why this label: shown on the page beside the filter. */
    @Column(length = 1000)
    private String reason;

    /** SENDER when the sender (or its company) was already known, WORDS when it was read off the mail. */
    private String method;

    private Double confidence;

    /** The filter's actions, copied from a filter that already files mail under the same label. */
    @Column(length = 1000)
    private String addLabelIds;
    @Column(length = 1000)
    private String removeLabelIds;
    private String forwardTo;

    /** The message that started it. */
    private String triggerMessageId;
    @Column(length = 500)
    private String triggerFrom;
    @Column(length = 500)
    private String triggerSubject;

    private Instant createdAt;

    /** Comma-separated ids of the older messages the filter was applied to, for undo. */
    // Unbounded text; "text" is a type in both PostgreSQL and H2 ('clob' exists only in H2).
    @Column(columnDefinition = "text")
    private String changedMessageIds;

    private Integer changedCount;

    /** Of those, the ones that were in the inbox and were archived by the filter's "skip inbox". */
    @Column(columnDefinition = "text")
    private String archivedMessageIds;

    /** Of those, the ones that were unread and were marked read by the filter. */
    @Column(columnDefinition = "text")
    private String markedReadMessageIds;

    private Instant undoneAt;

    /** Undone to be decided again: its sender is not held back, and is asked about anew. */
    @Column(columnDefinition = "boolean default false")
    private Boolean decideAgain;

    /** The label this filter's sorter created for it, deleted again on undo; null for an existing label. */
    private String createdLabelId;

    public Long getId() { return id; }
    public String getCreatedLabelId() { return createdLabelId; }
    public void setCreatedLabelId(String createdLabelId) { this.createdLabelId = createdLabelId; }
    public String getGmailFilterId() { return gmailFilterId; }
    public void setGmailFilterId(String v) { gmailFilterId = v; }
    public String getLabelId() { return labelId; }
    public void setLabelId(String v) { labelId = v; }
    public String getLabelName() { return labelName; }
    public void setLabelName(String v) { labelName = v; }
    public String getCriteriaFrom() { return criteriaFrom; }
    public void setCriteriaFrom(String v) { criteriaFrom = v; }
    public String getCriteriaQuery() { return criteriaQuery; }
    public void setCriteriaQuery(String v) { criteriaQuery = v; }
    public String getScope() { return scope; }
    public void setScope(String v) { scope = v; }
    public String getReason() { return reason; }
    public void setReason(String v) { reason = v; }
    public String getMethod() { return method; }
    public void setMethod(String v) { method = v; }
    public Double getConfidence() { return confidence; }
    public void setConfidence(Double v) { confidence = v; }
    public String getAddLabelIds() { return addLabelIds; }
    public void setAddLabelIds(String v) { addLabelIds = v; }
    public String getRemoveLabelIds() { return removeLabelIds; }
    public void setRemoveLabelIds(String v) { removeLabelIds = v; }
    public String getForwardTo() { return forwardTo; }
    public void setForwardTo(String v) { forwardTo = v; }
    public String getTriggerMessageId() { return triggerMessageId; }
    public void setTriggerMessageId(String v) { triggerMessageId = v; }
    public String getTriggerFrom() { return triggerFrom; }
    public void setTriggerFrom(String v) { triggerFrom = v; }
    public String getTriggerSubject() { return triggerSubject; }
    public void setTriggerSubject(String v) { triggerSubject = v; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant v) { createdAt = v; }
    public String getChangedMessageIds() { return changedMessageIds; }
    public void setChangedMessageIds(String v) { changedMessageIds = v; }
    public Integer getChangedCount() { return changedCount; }
    public void setChangedCount(Integer v) { changedCount = v; }
    public String getArchivedMessageIds() { return archivedMessageIds; }
    public void setArchivedMessageIds(String v) { archivedMessageIds = v; }
    public String getMarkedReadMessageIds() { return markedReadMessageIds; }
    public void setMarkedReadMessageIds(String v) { markedReadMessageIds = v; }
    public Instant getUndoneAt() { return undoneAt; }
    public void setUndoneAt(Instant v) { undoneAt = v; }
    public boolean isDecideAgain() { return Boolean.TRUE.equals(decideAgain); }
    public void setDecideAgain(boolean v) { decideAgain = v; }
}
