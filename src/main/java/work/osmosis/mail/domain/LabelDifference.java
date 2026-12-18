package work.osmosis.mail.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * An email whose labels in Gmail are not the ones the rule book gives it, found by the nightly replay. It waits
 * under "To check" until the owner keeps what it has (which pins it) or lets the rules have it.
 */
@Entity
public class LabelDifference {

    @Id
    private String gmailId;

    @Column(length = 1000)
    private String fromHeader;

    @Column(length = 1000)
    private String subject;

    /** The owner's labels on it in Gmail, as ids. */
    @Column(length = 2000)
    private String hasLabelIds;

    /** The labels the rule book gives it, as ids. */
    @Column(length = 2000)
    private String rulesLabelIds;

    private Instant foundAt;

    protected LabelDifference() {
    }

    public LabelDifference(String gmailId, String fromHeader, String subject, Collection<String> has,
                           Collection<String> rules) {
        this.gmailId = gmailId;
        this.fromHeader = fromHeader;
        this.subject = subject;
        this.foundAt = Instant.now();
        set(has, rules);
    }

    public void set(Collection<String> has, Collection<String> rules) {
        this.hasLabelIds = String.join(",", new TreeSet<>(has));
        this.rulesLabelIds = String.join(",", new TreeSet<>(rules));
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

    public Set<String> has() {
        return split(hasLabelIds);
    }

    public Set<String> rules() {
        return split(rulesLabelIds);
    }

    public Instant getFoundAt() {
        return foundAt;
    }

    private static Set<String> split(String ids) {
        return ids == null || ids.isBlank() ? new TreeSet<>() : new TreeSet<>(List.of(ids.split(",")));
    }
}
