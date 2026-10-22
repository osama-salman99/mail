package work.osmosis.mail.sort;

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
import work.osmosis.mail.domain.KnownLabel;
import work.osmosis.mail.domain.KnownLabelRepository;
import work.osmosis.mail.domain.MadeFilter;
import work.osmosis.mail.domain.MadeFilterRepository;
import work.osmosis.mail.domain.SeenMessage;
import work.osmosis.mail.domain.SeenMessageRepository;
import work.osmosis.mail.gmail.GmailClient;
import work.osmosis.mail.gmail.GoogleAuth;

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
        Sorter sorter = new Sorter(gmail, null, null, null, null, null, made, seen, mock(KnownLabelRepository.class), Duration.ofHours(12), 25);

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
        Sorter sorter = new Sorter(mock(GmailClient.class), null, null, null, null, null, made, seen, mock(KnownLabelRepository.class), Duration.ofHours(12), 25);

        sorter.undo(8L);

        assertFalse(fittrack.isDecideAgain());
        verify(seen, never()).deleteAll(any());
    }

    private static Sorter sorter(GmailClient gmail, KnownLabelRepository known) {
        GoogleAuth auth = mock(GoogleAuth.class);
        when(auth.isConnected()).thenReturn(true);
        return new Sorter(gmail, auth, null, null, null, null, mock(MadeFilterRepository.class),
                mock(SeenMessageRepository.class), known, Duration.ofHours(12), 25);
    }

    @Test
    void afterARestartLabelColoursComeFromTheDatabaseWithoutAskingGmail() throws Exception {
        GmailClient gmail = mock(GmailClient.class);
        KnownLabelRepository known = mock(KnownLabelRepository.class);
        when(known.findAll()).thenReturn(List.of(new KnownLabel("Label_1", "Orders", "#68dfa9", "#1a764d",
                java.time.Instant.now().minus(Duration.ofHours(5)))));

        Sorter sorter = sorter(gmail, known);

        assertEquals("#68dfa9", sorter.label("Label_1").background());
        assertEquals("Orders", sorter.label("Label_1").name());
        verify(gmail, never()).labels();
    }

    @Test
    void labelColoursADayOldAreReadOnceFromGmailAndKept() throws Exception {
        GmailClient gmail = mock(GmailClient.class);
        when(gmail.labels()).thenReturn(List.of(new GmailClient.Label("Label_1", "Orders", "user", "#000000", "#ffffff"),
                new GmailClient.Label("INBOX", "INBOX", "system")));
        KnownLabelRepository known = mock(KnownLabelRepository.class);
        when(known.findAll()).thenReturn(List.of(new KnownLabel("Label_1", "Orders", "#68dfa9", "#1a764d",
                java.time.Instant.now().minus(Duration.ofHours(25)))));

        Sorter sorter = sorter(gmail, known);

        assertEquals("#000000", sorter.label("Label_1").background());
        sorter.label("Label_1");
        sorter.label("Label_2");
        verify(gmail, org.mockito.Mockito.times(1)).labels();
        verify(known).saveAll(any());
    }

    @Test
    void anEmailNoRuleCanPlaceIsLabelledAloneAndTheRulesAreSentForRepair() throws Exception {
        GmailClient gmail = mock(GmailClient.class);
        GoogleAuth auth = mock(GoogleAuth.class);
        when(auth.isConnected()).thenReturn(true);
        Learner learner = mock(Learner.class);
        Model model = new Model();
        model.addFilters(List.of(), java.util.Map.of("L1", "Orders"));
        when(learner.learn(any())).thenReturn(model);
        when(gmail.search(any(), any(), org.mockito.ArgumentMatchers.anyInt())).thenReturn(List.of("M9"));
        // No sender address to go on: no rule can place it.
        when(gmail.message("M9")).thenReturn(new GmailClient.Message("M9", List.of("INBOX"), "", "Your order", java.time.Instant.now()));
        LabelAdvisor advisor = mock(LabelAdvisor.class);
        when(advisor.adviseEmails(any(), any())).thenReturn(java.util.Map.of("m9", new LabelAdvisor.Advice("Orders", null, "an order")));
        RulesRepair repair = mock(RulesRepair.class);
        SeenMessageRepository seen = mock(SeenMessageRepository.class);
        Sorter sorter = new Sorter(gmail, auth, learner, null, advisor, repair, mock(MadeFilterRepository.class),
                seen, mock(KnownLabelRepository.class), Duration.ofHours(12), 25);

        sorter.scheduled();

        verify(gmail).modify(List.of("M9"), List.of("L1"), List.of());
        verify(gmail, never()).createFilter(any(), any(), any(), any(), any());
        verify(seen).save(org.mockito.ArgumentMatchers.argThat(r -> "LABELLED".equals(r.getOutcome())));
        verify(repair).request(List.of(new RulesRepair.Gap("", "Your order", "No sender address could be read.", "Orders")));
    }
}
