package work.osmosis.mail.sort;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class ReplayTest {

    private static final Set<String> LABELS = Set.of("Label_1", "Label_2", "Label_3");

    @Test
    void anEmailCarryingWhatItsFiltersAddDoesNotDiffer() {
        var found = Replay.compare(List.of("m1", "m2"),
                Map.of("m1", Set.of("Label_1", "Label_2")),
                Map.of("m1", Set.of("Label_2", "Label_1")), Map.of(), LABELS);

        assertTrue(found.isEmpty(), "two filters add up; an email no filter matches has no label");
    }

    @Test
    void aLabelNoFilterGivesAndAFilterLabelThatIsMissingBothDiffer() {
        var found = Replay.compare(List.of("m1", "m2"),
                Map.of("m1", Set.of("Label_1")),
                Map.of("m2", Set.of("Label_2")), Map.of(), LABELS);

        assertEquals(List.of(new Replay.Differs("m1", Set.of("Label_1"), Set.of()),
                new Replay.Differs("m2", Set.of(), Set.of("Label_2"))), found);
    }

    @Test
    void anEmailDecidedOnItsOwnKeepsItsLabelsWhateverTheFiltersSay() {
        var found = Replay.compare(List.of("m1", "m2"),
                Map.of("m1", Set.of("Label_3")),
                Map.of("m1", Set.of("Label_1"), "m2", Set.of("Label_1")),
                Map.of("m1", Set.of("Label_3"), "m2", Set.of()), LABELS);

        assertTrue(found.isEmpty(), "the pin wins, also a pin that says no label at all");
    }

    @Test
    void aPinTheEmailNoLongerMatchesDiffers() {
        var found = Replay.compare(List.of("m1"), Map.of("m1", Set.of("Label_2")), Map.of(),
                Map.of("m1", Set.of("Label_3")), LABELS);

        assertEquals(List.of(new Replay.Differs("m1", Set.of("Label_2"), Set.of("Label_3"))), found);
    }

    @Test
    void aPinNamingADeletedLabelDoesNotAskForItBack() {
        var found = Replay.compare(List.of("m1"), Map.of("m1", Set.of("Label_1")), Map.of(),
                Map.of("m1", Set.of("Label_1", "Label_77")), LABELS);

        assertTrue(found.isEmpty());
    }

    @Test
    void theAnswerDoesNotDependOnTheOrderEmailsComeIn() {
        Map<String, Set<String>> has = Map.of("m1", Set.of("Label_1"), "m3", Set.of("Label_2"));

        assertEquals(Replay.compare(List.of("m1", "m2", "m3"), has, Map.of(), Map.of(), LABELS),
                Replay.compare(List.of("m3", "m2", "m1"), has, Map.of(), Map.of(), LABELS));
    }

    @Test
    void aFiltersCriteriaBecomeTheGmailSearchThatFindsItsMail() throws Exception {
        ObjectMapper json = new ObjectMapper();

        assertEquals("from:(amazon.nl OR amazon.de)", Replay.query(json.readTree("{\"from\":\"amazon.nl OR amazon.de\"}")));
        assertEquals("from:(shop.example) -subject:{job}",
                Replay.query(json.readTree("{\"from\":\"shop.example\",\"query\":\"-subject:{job}\"}")));
        assertEquals("to:(me@site.example) subject:(invoice) \"Globex\" -{unsubscribe} has:attachment larger:5000",
                Replay.query(json.readTree("{\"to\":\"me@site.example\",\"subject\":\"invoice\",\"query\":\"\\\"Globex\\\"\","
                        + "\"negatedQuery\":\"unsubscribe\",\"hasAttachment\":true,\"size\":5000,\"sizeComparison\":\"larger\"}")));
        assertNull(Replay.query(json.readTree("{}")), "a filter with nothing to search for is not run over all mail");
    }
}
