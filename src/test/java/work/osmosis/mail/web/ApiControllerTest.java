package work.osmosis.mail.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import work.osmosis.mail.domain.MadeFilterRepository;
import work.osmosis.mail.domain.SeenMessage;
import work.osmosis.mail.domain.SeenMessageRepository;
import work.osmosis.mail.gmail.GmailClient;
import work.osmosis.mail.gmail.GoogleAuth;
import work.osmosis.mail.sort.Sorter;

class ApiControllerTest {

    private static SeenMessage labelled(String id, String label, String gap) {
        SeenMessage m = new SeenMessage(id);
        m.setFromHeader("Ann <ann@gmail.com>");
        m.setSubject("Dinner");
        m.setSeenAt(Instant.parse("2030-11-18T10:00:00Z"));
        m.setOutcome("LABELLED");
        m.setGuessLabel(label);
        m.setGapReason(gap);
        return m;
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyEmailLabelledOnItsOwnIsListedNotOnlyTheMissedOnes() {
        // A person's mail is labelled alone with no gap in the rules; before, the page never showed it anywhere.
        SeenMessageRepository seen = mock(SeenMessageRepository.class);
        when(seen.findTop100ByOutcomeOrderBySeenAtDesc("LABELLED")).thenReturn(List.of(
                labelled("m1", "Other", null), labelled("m2", "Jobs/Uncategorized", "A hiring site naming no company.")));
        Sorter sorter = mock(Sorter.class);
        when(sorter.labelNamed("Other")).thenReturn(new GmailClient.Label("Label_9", "Other", "user", "#cccccc", "#000000"));
        ApiController api = new ApiController(mock(GoogleAuth.class), sorter, mock(MadeFilterRepository.class), seen);

        List<Map<String, Object>> alone = (List<Map<String, Object>>) api.state().get("alone");

        assertEquals(2, alone.size());
        assertEquals("m1", alone.get(0).get("id"));
        assertEquals("Other", alone.get(0).get("label"));
        assertEquals("#cccccc", alone.get(0).get("labelBackground"));
        assertEquals(false, alone.get(0).get("missed"));
        assertEquals(true, alone.get(1).get("missed"));
    }
}
