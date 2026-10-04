package work.osmosis.mailsorter.sort;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import work.osmosis.mailsorter.gmail.GmailClient;

class LearnerTest {

    /** 120 messages, newest first; the sender is "s" + (i % senders). */
    private static GmailClient mailbox(int senders) {
        return new GmailClient(null, new ObjectMapper()) {
            @Override
            public List<String> search(String query, String labelId, int max) {
                return IntStream.range(0, Math.min(120, max)).mapToObj(String::valueOf).toList();
            }

            @Override
            public Message message(String id) {
                int i = Integer.parseInt(id);
                return new Message(id, List.of(), "s" + (i % senders) + "@shop.example", "x", Instant.EPOCH);
            }
        };
    }

    @Test
    void takesTheLatestFromDifferentSendersFirst() throws Exception {
        List<String> ids = new Learner(mailbox(1000)).sample(null, "L", 5).stream().map(GmailClient.Message::id).toList();
        assertEquals(List.of("0", "1", "2", "3", "4"), ids);
    }

    @Test
    void topsUpWithRepeatsWhenThereAreTooFewSenders() throws Exception {
        List<String> ids = new Learner(mailbox(3)).sample(null, "L", 5).stream().map(GmailClient.Message::id).toList();
        // s0, s1, s2 first (ids 0-2), then the newest repeats (ids 3, 4).
        assertEquals(List.of("0", "1", "2", "3", "4"), ids);
    }

    @Test
    void differentSendersAreFoundBeyondTheFirstRound() throws Exception {
        // With 61 senders the 61st first appears at id 60, past the first parallel round of 50.
        List<String> ids = new Learner(mailbox(61)).sample(null, "L", 61).stream().map(GmailClient.Message::id).toList();
        assertEquals(61, ids.stream().distinct().count());
        assertEquals("60", ids.get(60));
    }
}
