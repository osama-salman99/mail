package work.osmosis.mailsorter.sort;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import work.osmosis.mailsorter.domain.MadeFilter;
import work.osmosis.mailsorter.domain.MadeFilterRepository;
import work.osmosis.mailsorter.domain.SeenMessage;
import work.osmosis.mailsorter.domain.SeenMessageRepository;
import work.osmosis.mailsorter.gmail.GmailClient;

class SorterTest {

    @Test
    void unlabelledMailIsLookedAtHoweverOld() {
        // Emails from before a two-day window must not stay unlabelled.
        assertFalse(Sorter.NEW_UNLABELLED.contains("newer_than"), Sorter.NEW_UNLABELLED);
        assertFalse(Sorter.NEW_UNLABELLED.contains("after:"), Sorter.NEW_UNLABELLED);
        assertTrue(Sorter.NEW_UNLABELLED.contains("has:nouserlabels"), Sorter.NEW_UNLABELLED);
    }

    private static MadeFilter filter(String from) {
        MadeFilter f = new MadeFilter();
        f.setCriteriaFrom(from);
        f.setGmailFilterId("g-" + from);
        f.setAddLabelIds("Label_15");
        f.setChangedMessageIds("m1,m2");
        f.setCreatedLabelId("Label_15");
        return f;
    }

    @Test
    void anUndoneSenderIsHeldBackButOneToDecideAgainIsNot() {
        MadeFilter undone = filter("fittrack.example");
        MadeFilter again = filter("shop.app");
        again.setDecideAgain(true);

        assertEquals(Set.of("fittrack.example"), Sorter.heldBack(List.of(undone, again)));
    }

    @Test
    void decidingAgainUndoesTheFilterAndForgetsItsMailWasFiled() throws Exception {
        GmailClient gmail = mock(GmailClient.class);
        MadeFilterRepository made = mock(MadeFilterRepository.class);
        SeenMessageRepository seen = mock(SeenMessageRepository.class);
        MadeFilter shop = filter("shop.app");
        when(made.findById(7L)).thenReturn(Optional.of(shop));
        List<SeenMessage> filed = List.of(new SeenMessage("m1"));
        when(seen.findByMadeFilterId(any())).thenReturn(filed);
        Sorter sorter = new Sorter(gmail, null, null, null, null, made, seen, Duration.ofHours(12), 25);

        sorter.undo(7L, true);

        verify(gmail).deleteFilter("g-shop.app");
        verify(gmail).modify(List.of("m1", "m2"), List.of(), List.of("Label_15"));
        verify(gmail).deleteLabel("Label_15");
        verify(seen).deleteAll(filed);
        assertTrue(shop.isDecideAgain());
        assertTrue(shop.getUndoneAt() != null);
    }

    @Test
    void aPlainUndoKeepsTheSenderHeldBack() throws Exception {
        MadeFilterRepository made = mock(MadeFilterRepository.class);
        SeenMessageRepository seen = mock(SeenMessageRepository.class);
        MadeFilter fittrack = filter("fittrack.example");
        when(made.findById(8L)).thenReturn(Optional.of(fittrack));
        Sorter sorter = new Sorter(mock(GmailClient.class), null, null, null, null, made, seen, Duration.ofHours(12), 25);

        sorter.undo(8L);

        assertFalse(fittrack.isDecideAgain());
        verify(seen, never()).deleteAll(any());
    }
}
