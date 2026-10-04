package work.osmosis.mailsorter.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.time.Instant;

/**
 * A Gmail label's name and colours as last read. Labels hardly change, so they are read from Gmail
 * at most once a day and kept here, where a restart does not lose them.
 */
@Entity
public class KnownLabel {

    @Id
    private String labelId;

    @Column(length = 500)
    private String name;

    @Column(length = 20)
    private String background;

    @Column(length = 20)
    private String textColour;

    private Instant readAt;

    protected KnownLabel() {
    }

    public KnownLabel(String labelId, String name, String background, String textColour, Instant readAt) {
        this.labelId = labelId;
        this.name = name;
        this.background = background;
        this.textColour = textColour;
        this.readAt = readAt;
    }

    public String getLabelId() { return labelId; }
    public String getName() { return name; }
    public String getBackground() { return background; }
    public String getTextColour() { return textColour; }
    public Instant getReadAt() { return readAt; }
}
