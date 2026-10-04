package work.osmosis.mailsorter.sort;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import work.osmosis.mailsorter.domain.KnownHeader;
import work.osmosis.mailsorter.domain.KnownHeaderRepository;
import work.osmosis.mailsorter.gmail.GmailClient;

class LearnerTest {

    /** Counts the messages actually asked of Gmail. */
    private final AtomicInteger fetched = new AtomicInteger();

    /** An in-memory stand-in for the stored headers: just findAllById and saveAll. */
    @SuppressWarnings("unchecked")
    private static KnownHeaderRepository store() {
        Map<String, KnownHeader> rows = new HashMap<>();
        return (KnownHeaderRepository) Proxy.newProxyInstance(LearnerTest.class.getClassLoader(),
                new Class<?>[] {KnownHeaderRepository.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "findAllById" -> {
                        List<KnownHeader> out = new ArrayList<>();
                        for (Object id : (Iterable<Object>) args[0]) {
                            if (rows.containsKey(id)) {
                                out.add(rows.get(id));
                            }
                        }
                        yield out;
                    }
                    case "saveAll" -> {
                        for (KnownHeader h : (Iterable<KnownHeader>) args[0]) {
                            rows.put(h.getGmailId(), h);
                        }
                        yield args[0];
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private Learner learner(int senders) {
        return new Learner(mailbox(senders), store());
    }

    /** 120 messages, newest first; the sender is "s" + (i % senders). */
    private GmailClient mailbox(int senders) {
        return new GmailClient(null, new ObjectMapper()) {
            @Override
            public List<String> search(String query, String labelId, int max) {
                return IntStream.range(0, Math.min(120, max)).mapToObj(String::valueOf).toList();
            }

            @Override
            public Message message(String id) {
                fetched.incrementAndGet();
                int i = Integer.parseInt(id);
                return new Message(id, List.of(), "s" + (i % senders) + "@shop.example", "x", Instant.EPOCH);
            }
        };
    }

    @Test
    void takesTheLatestFromDifferentSendersFirst() throws Exception {
        List<String> ids = learner(1000).sample(null, "L", 5).stream().map(GmailClient.Message::id).toList();
        assertEquals(List.of("0", "1", "2", "3", "4"), ids);
    }

    @Test
    void topsUpWithRepeatsWhenThereAreTooFewSenders() throws Exception {
        List<String> ids = learner(3).sample(null, "L", 5).stream().map(GmailClient.Message::id).toList();
        // s0, s1, s2 first (ids 0-2), then the newest repeats (ids 3, 4).
        assertEquals(List.of("0", "1", "2", "3", "4"), ids);
    }

    @Test
    void differentSendersAreFoundBeyondTheFirstRound() throws Exception {
        // With 61 senders the 61st first appears at id 60, past the first parallel round of 50.
        List<String> ids = learner(61).sample(null, "L", 61).stream().map(GmailClient.Message::id).toList();
        assertEquals(61, ids.stream().distinct().count());
        assertEquals("60", ids.get(60));
    }

    @Test
    void aSecondLearnOnlyAsksGmailAboutNewMail() throws Exception {
        Learner learner = learner(3);
        learner.sample(null, "L", 5);
        int first = fetched.get();
        List<String> ids = learner.sample(null, "L", 5).stream().map(GmailClient.Message::id).toList();
        assertEquals(first, fetched.get(), "everything was read before");
        assertEquals(List.of("0", "1", "2", "3", "4"), ids);
    }
}
