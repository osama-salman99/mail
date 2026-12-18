package work.osmosis.mail.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.time.Instant;
import java.util.Collection;
import java.util.Set;
import java.util.TreeSet;

/**
 * The labels one email keeps whatever the filters say: a decision made for that email alone (by the owner's hand,
 * or by Claude for mail no rule fitted). With the filters these are the whole rule book: an email's labels are its
 * pin when it has one, else what every matching filter adds.
 */
@Entity
public class PinnedLabel {

    /** The owner said so: moved it in the app, or kept a label that differed from the rules. */
    public static final String OWNER = "OWNER";
    /** Claude labelled this one email, with no filter made. */
    public static final String CLAUDE = "CLAUDE";

    @Id
    private String gmailId;

    /** The ids of the owner's labels it carries, sorted, with commas between; empty for none. */
    @Column(length = 2000)
    private String labelIds;

    @Column(length = 16)
    private String source;

    private Instant pinnedAt;

    protected PinnedLabel() {
    }

    public PinnedLabel(String gmailId, Collection<String> labelIds, String source) {
        this.gmailId = gmailId;
        this.labelIds = String.join(",", new TreeSet<>(labelIds));
        this.source = source;
        this.pinnedAt = Instant.now();
    }

    public String getGmailId() {
        return gmailId;
    }

    public Set<String> labels() {
        Set<String> out = new TreeSet<>();
        if (labelIds != null && !labelIds.isBlank()) {
            out.addAll(java.util.List.of(labelIds.split(",")));
        }
        return out;
    }

    public String getSource() {
        return source;
    }

    public Instant getPinnedAt() {
        return pinnedAt;
    }
}
