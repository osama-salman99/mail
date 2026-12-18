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
import work.osmosis.mail.domain.SettingRepository;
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
        Sorter sorter = new Sorter(gmail, null, null, null, null, null, new Leader("jdbc:h2:mem:test", "", ""), made, seen, mock(KnownLabelRepository.class), mock(SettingRepository.class), mock(work.osmosis.mail.domain.PinnedLabelRepository.class), Duration.ofHours(12), 25);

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
        Sorter sorter = new Sorter(mock(GmailClient.class), null, null, null, null, null, new Leader("jdbc:h2:mem:test", "", ""), made, seen, mock(KnownLabelRepository.class), mock(SettingRepository.class), mock(work.osmosis.mail.domain.PinnedLabelRepository.class), Duration.ofHours(12), 25);

        sorter.undo(8L);

        assertFalse(fittrack.isDecideAgain());
        verify(seen, never()).deleteAll(any());
    }

    @Test
    void undoKeepsTheLabelItMadeWhenAnotherFilterFilesThereOrMailStillCarriesIt() throws Exception {
        // Deleting a label strips it from every email and breaks every filter that adds it, not only this one's.
        MadeFilterRepository made = mock(MadeFilterRepository.class);
        MadeFilter first = filter("northwind.example");
        MadeFilter second = filter("mail3.guide.co");
        when(made.findById(1L)).thenReturn(Optional.of(first));
        when(made.findById(2L)).thenReturn(Optional.of(second));
        GmailClient gmail = mock(GmailClient.class);
        when(gmail.filters()).thenReturn(List.of(new GmailClient.Filter("g-other", "northwind.example", null, null, null,
                List.of("Label_15"), List.of(), null)));
        Sorter sorter = new Sorter(gmail, null, null, null, null, null, new Leader("jdbc:h2:mem:test", "", ""), made,
                mock(SeenMessageRepository.class), mock(KnownLabelRepository.class), mock(SettingRepository.class), mock(work.osmosis.mail.domain.PinnedLabelRepository.class), Duration.ofHours(12), 25);

        sorter.undo(1L);
        verify(gmail, never()).deleteLabel(any());

        when(gmail.filters()).thenReturn(List.of());
        when(gmail.search(null, "Label_15", 1)).thenReturn(List.of("m9"));
        sorter.undo(2L);
        verify(gmail, never()).deleteLabel(any());
    }

    @Test
    void movingAFilterTakesItBackAndRemakesItUnderThePickedLabelWithoutHoldingTheSenderBack() throws Exception {
        GmailClient gmail = mock(GmailClient.class);
        when(gmail.labels()).thenReturn(List.of(new GmailClient.Label("Label_15", "Jobs/Northwind", "user"),
                new GmailClient.Label("Label_20", "Orders", "user")));
        when(gmail.createFilter(any(), any(), any(), any(), any())).thenReturn("g-new");
        when(gmail.search("from:(northwind.example)", null, Sorter.RETRO_LIMIT)).thenReturn(List.of("m1", "m2"));
        MadeFilterRepository made = mock(MadeFilterRepository.class);
        MadeFilter old = filter("northwind.example");
        old.setLabelId("Label_15");
        old.setLabelName("Jobs/Northwind");
        old.setScope("SITE");
        when(made.findById(5L)).thenReturn(Optional.of(old));
        when(made.save(any())).thenAnswer(i -> i.getArgument(0));
        SeenMessageRepository seen = mock(SeenMessageRepository.class);
        SeenMessage filed = new SeenMessage("m1");
        when(seen.findByMadeFilterId(any())).thenReturn(List.of(filed));
        Model model = new Model();
        model.addFilters(List.of(new GmailClient.Filter("g-orders", "amazon.nl", null, null, null, List.of("Label_20"),
                List.of("INBOX"), null)), java.util.Map.of("Label_15", "Jobs/Northwind", "Label_20", "Orders"));
        Sorter sorter = new Sorter(gmail, null, null, null, null, null, new Leader("jdbc:h2:mem:test", "", ""), made, seen,
                mock(KnownLabelRepository.class), mock(SettingRepository.class), mock(work.osmosis.mail.domain.PinnedLabelRepository.class), Duration.ofHours(12), 25);
        java.lang.reflect.Field f = Sorter.class.getDeclaredField("model");
        f.setAccessible(true);
        f.set(sorter, model);

        MadeFilter moved = sorter.move(5L, "Label_20");

        verify(gmail).deleteFilter("g-northwind.example");
        verify(gmail).modify(List.of("m1", "m2"), List.of(), List.of("Label_15"));
        verify(gmail).createFilter("northwind.example", null, List.of("Label_20"), List.of("INBOX"), null);
        assertTrue(old.getUndoneAt() != null);
        assertTrue(old.isDecideAgain(), "moved, not held back");
        assertEquals("Label_20", moved.getLabelId());
        assertEquals(Sorter.OWNER, moved.getMethod());
        assertEquals("Orders", filed.getGuessLabel());
    }

    @Test
    void movingOneEmailSwapsMailsLabelForThePickedOneAndMakesNoFilter() throws Exception {
        GmailClient gmail = mock(GmailClient.class);
        when(gmail.labels()).thenReturn(List.of(new GmailClient.Label("Label_9", "Other", "user"),
                new GmailClient.Label("Label_30", "Friends", "user")));
        when(gmail.message("m7")).thenReturn(new GmailClient.Message("m7", List.of("INBOX", "Label_30"), "a@b.example", "hi", null));
        SeenMessageRepository seen = mock(SeenMessageRepository.class);
        SeenMessage email = new SeenMessage("m7");
        email.setOutcome("LABELLED");
        email.setGuessLabel("Other");
        when(seen.findById("m7")).thenReturn(Optional.of(email));
        KnownLabelRepository known = mock(KnownLabelRepository.class);
        GoogleAuth auth = mock(GoogleAuth.class);
        Sorter sorter = new Sorter(gmail, auth, null, null, null, null, new Leader("jdbc:h2:mem:test", "", ""),
                mock(MadeFilterRepository.class), seen, known, mock(SettingRepository.class), mock(work.osmosis.mail.domain.PinnedLabelRepository.class), Duration.ofHours(12), 25);

        sorter.moveEmail("m7", "Label_30");

        verify(gmail).modify(List.of("m7"), List.of("Label_30"), List.of("Label_9"));
        verify(gmail, never()).createFilter(any(), any(), any(), any(), any());
        assertEquals("Friends", email.getGuessLabel());
        assertTrue(email.getCheckedAt() != null, "a moved email has been looked at, so it leaves To check");
    }

    @Test
    void anEmailAFilterFiledIsMovedByItsFilterNotAlone() throws Exception {
        SeenMessageRepository seen = mock(SeenMessageRepository.class);
        SeenMessage email = new SeenMessage("m8");
        email.setOutcome("FILED");
        when(seen.findById("m8")).thenReturn(Optional.of(email));
        GmailClient gmail = mock(GmailClient.class);
        Sorter sorter = new Sorter(gmail, null, null, null, null, null, new Leader("jdbc:h2:mem:test", "", ""),
                mock(MadeFilterRepository.class), seen, mock(KnownLabelRepository.class), mock(SettingRepository.class), mock(work.osmosis.mail.domain.PinnedLabelRepository.class), Duration.ofHours(12), 25);

        org.junit.jupiter.api.Assertions.assertThrows(Sorter.MoveRefused.class, () -> sorter.moveEmail("m8", "Label_30"));
        verify(gmail, never()).modify(any(), any(), any());
    }

    private static Sorter sorter(GmailClient gmail, KnownLabelRepository known) {
        GoogleAuth auth = mock(GoogleAuth.class);
        when(auth.isConnected()).thenReturn(true);
        return new Sorter(gmail, auth, null, null, null, null, new Leader("jdbc:h2:mem:test", "", ""), mock(MadeFilterRepository.class),
                mock(SeenMessageRepository.class), known, mock(SettingRepository.class), mock(work.osmosis.mail.domain.PinnedLabelRepository.class), Duration.ofHours(12), 25);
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

    /** A Sorter whose rules cannot place M9 (no sender address), with Claude answering {@code answer}. */
    private record Unplaceable(Sorter sorter, GmailClient gmail, LabelAdvisor advisor, MissedMail missed,
                               SeenMessageRepository seen, java.util.Map<String, SeenMessage> saved,
                               SettingRepository settings) { }

    private static Unplaceable unplaceable(LabelAdvisor.Advice answer) throws Exception {
        return unplaceable(answer, "");
    }

    private static Unplaceable unplaceable(LabelAdvisor.Advice answer, String from) throws Exception {
        GmailClient gmail = mock(GmailClient.class);
        GoogleAuth auth = mock(GoogleAuth.class);
        when(auth.isConnected()).thenReturn(true);
        Learner learner = mock(Learner.class);
        Model model = new Model();
        model.addFilters(List.of(), java.util.Map.of("L1", "Orders"));
        when(learner.learn(any())).thenReturn(model);
        when(gmail.search(any(), any(), org.mockito.ArgumentMatchers.anyInt())).thenReturn(List.of("M9"));
        when(gmail.message("M9")).thenReturn(new GmailClient.Message("M9", List.of("INBOX"), from, "Your order", java.time.Instant.now()));
        LabelAdvisor advisor = mock(LabelAdvisor.class);
        if (answer == null) {
            when(advisor.adviseEmails(any(), any(), any())).thenThrow(new LabelAdvisor.AdvisorException("container down"));
        } else {
            when(advisor.adviseEmails(any(), any(), any())).thenReturn(java.util.Map.of("m9", answer));
        }
        // The database: what was saved is what the next pass finds.
        java.util.Map<String, SeenMessage> saved = new java.util.HashMap<>();
        SeenMessageRepository seen = mock(SeenMessageRepository.class);
        when(seen.save(any())).thenAnswer(i -> { SeenMessage m = i.getArgument(0); saved.put(m.getGmailId(), m); return m; });
        when(seen.findById(any())).thenAnswer(i -> Optional.ofNullable(saved.get(i.<String>getArgument(0))));
        MissedMail missed = mock(MissedMail.class);
        SettingRepository settings = mock(SettingRepository.class);
        pins = mock(work.osmosis.mail.domain.PinnedLabelRepository.class);
        Sorter sorter = new Sorter(gmail, auth, learner, null, advisor, missed, new Leader("jdbc:h2:mem:test", "", ""), mock(MadeFilterRepository.class),
                seen, mock(KnownLabelRepository.class), settings, pins, Duration.ofHours(12), 25);
        return new Unplaceable(sorter, gmail, advisor, missed, seen, saved, settings);
    }

    /** The pins of the sorter {@link #unplaceable} made last. */
    private static work.osmosis.mail.domain.PinnedLabelRepository pins = mock(work.osmosis.mail.domain.PinnedLabelRepository.class);

    @Test
    void anEmailClaudeLabelsOnItsOwnIsWrittenDownSoAReplayGivesItThatLabelAgain() throws Exception {
        Unplaceable u = unplaceable(new LabelAdvisor.Advice("Orders", null, "an order"));

        u.sorter().scheduled();

        org.mockito.ArgumentCaptor<work.osmosis.mail.domain.PinnedLabel> pin =
                org.mockito.ArgumentCaptor.forClass(work.osmosis.mail.domain.PinnedLabel.class);
        verify(pins).save(pin.capture());
        assertEquals(1, pin.getValue().labels().size());
        assertEquals(work.osmosis.mail.domain.PinnedLabel.CLAUDE, pin.getValue().getSource());
    }

    @Test
    void aFinishedCheckIsKeptSoTheTimeOutlivesARestart() throws Exception {
        Unplaceable u = unplaceable(new LabelAdvisor.Advice("Orders", null, "an order"));

        u.sorter().scheduled();

        org.mockito.ArgumentCaptor<String> at = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(u.settings()).write(org.mockito.ArgumentMatchers.eq(Sorter.LAST_CHECK), at.capture());
        assertEquals(u.sorter().lastCheck(), java.time.Instant.parse(at.getValue()));
    }

    @Test
    void afterARestartOrOnTheCopyWithoutTheLockTheLastCheckComesFromTheDatabase() {
        SettingRepository settings = mock(SettingRepository.class);
        when(settings.read(Sorter.LAST_CHECK)).thenReturn(Optional.of("2030-11-28T10:00:00Z"));
        Sorter fresh = new Sorter(mock(GmailClient.class), null, null, null, null, null, new Leader("jdbc:h2:mem:test", "", ""),
                mock(MadeFilterRepository.class), mock(SeenMessageRepository.class), mock(KnownLabelRepository.class), settings,
                mock(work.osmosis.mail.domain.PinnedLabelRepository.class), Duration.ofHours(12), 25);

        assertEquals(java.time.Instant.parse("2030-11-28T10:00:00Z"), fresh.lastCheck());
    }

    @Test
    void whenClaudeCannotBeAskedAboutNewSendersThePageIsToldSoAfterThePass() throws Exception {
        Unplaceable u = unplaceable(new LabelAdvisor.Advice("Orders", null, "an order"), "Shop <news@shop.example>");
        when(u.advisor().advise(any(), any(), any())).thenThrow(new LabelAdvisor.AdvisorException("container down"));

        u.sorter().scheduled();

        verify(u.advisor()).advise(any(), any(), any());
        assertTrue(u.sorter().lastProblem() != null && u.sorter().lastProblem().startsWith("Could not ask Claude"),
                "the problem must outlive the end of the pass, got " + u.sorter().lastProblem());
    }

    @Test
    void anEmailNoRuleCanPlaceIsLabelledAloneAndCountedForThePhone() throws Exception {
        Unplaceable u = unplaceable(new LabelAdvisor.Advice("Orders", null, "an order"));

        u.sorter().scheduled();

        verify(u.gmail()).modify(List.of("M9"), List.of("L1"), List.of());
        verify(u.gmail(), never()).createFilter(any(), any(), any(), any(), any());
        SeenMessage m9 = u.saved().get("M9");
        assertEquals("LABELLED", m9.getOutcome());
        assertEquals("No sender address could be read.", m9.getGapReason(), "listed as missed by the rules");
        verify(u.missed()).flush();
    }

    @Test
    void aPersonEmailIsLabelledAloneWithoutCountingAsMissed() throws Exception {
        Unplaceable u = unplaceable(new LabelAdvisor.Advice("Orders", null, "an order"), "Friend <friend@gmail.com>");

        u.sorter().scheduled();
        u.sorter().scheduled();

        verify(u.gmail()).modify(List.of("M9"), List.of("L1"), List.of());
        verify(u.gmail(), never()).createFilter(any(), any(), any(), any(), any());
        verify(u.advisor(), org.mockito.Mockito.times(1)).adviseEmails(any(), any(), any());
        assertEquals("LABELLED", u.saved().get("M9").getOutcome());
        assertEquals(null, u.saved().get("M9").getGapReason(), "writing from a personal address is not a gap in the rules");
    }

    @Test
    void aPersonEmailClaudeCouldNotPlaceIsCountedAsMissed() throws Exception {
        Unplaceable u = unplaceable(new LabelAdvisor.Advice(null, null, "cannot tell"), "Friend <friend@gmail.com>");

        u.sorter().scheduled();
        u.sorter().scheduled();

        verify(u.advisor(), org.mockito.Mockito.times(1)).adviseEmails(any(), any(), any());
        assertEquals("LEFT", u.saved().get("M9").getOutcome());
        assertTrue(u.saved().get("M9").getGapReason() != null, "it stays unlabelled, so it is a miss");
    }

    @Test
    void anEmailClaudeHasSeenIsNeverAskedAboutAgain() throws Exception {
        // Claude answered, but with no label: the email stays unlabelled in Gmail and comes up in every search.
        Unplaceable u = unplaceable(new LabelAdvisor.Advice(null, null, "cannot tell"));

        u.sorter().scheduled();
        u.sorter().scheduled();

        verify(u.advisor(), org.mockito.Mockito.times(1)).adviseEmails(any(), any(), any());
        assertEquals("LEFT", u.saved().get("M9").getOutcome());
        assertEquals("No sender address could be read.", u.saved().get("M9").getGapReason());
    }

    @Test
    void anEmailClaudeCouldNotBeReachedForIsAskedAgainAndNotYetReported() throws Exception {
        Unplaceable u = unplaceable(null);

        u.sorter().scheduled();
        u.sorter().scheduled();

        verify(u.advisor(), org.mockito.Mockito.times(2)).adviseEmails(any(), any(), any());
        assertEquals(null, u.saved().get("M9").getGapReason());
        verify(u.missed(), org.mockito.Mockito.times(2)).claudeFailed();
        verify(u.missed(), never()).claudeAnswered();
    }

    @Test
    void anAnswerFromClaudeEndsAnOutage() throws Exception {
        Unplaceable u = unplaceable(new LabelAdvisor.Advice("Orders", null, "an order"));

        u.sorter().scheduled();

        verify(u.missed()).claudeAnswered();
        verify(u.missed(), never()).claudeFailed();
    }

    @Test
    void aNewFilterLeavesEmailsDecidedOnTheirOwnAsTheyAre() throws Exception {
        GmailClient gmail = mock(GmailClient.class);
        when(gmail.labels()).thenReturn(List.of(new GmailClient.Label("Label_15", "Jobs/Northwind", "user"),
                new GmailClient.Label("Label_20", "Orders", "user")));
        when(gmail.createFilter(any(), any(), any(), any(), any())).thenReturn("g-new");
        when(gmail.search("from:(northwind.example)", null, Sorter.RETRO_LIMIT)).thenReturn(List.of("m1", "m2", "m3"));
        MadeFilterRepository made = mock(MadeFilterRepository.class);
        MadeFilter old = filter("northwind.example");
        old.setLabelId("Label_15");
        old.setLabelName("Jobs/Northwind");
        old.setScope("SITE");
        when(made.findById(5L)).thenReturn(Optional.of(old));
        when(made.save(any())).thenAnswer(i -> i.getArgument(0));
        SeenMessageRepository seen = mock(SeenMessageRepository.class);
        when(seen.findByMadeFilterId(any())).thenReturn(List.of());
        work.osmosis.mail.domain.PinnedLabelRepository pins = mock(work.osmosis.mail.domain.PinnedLabelRepository.class);
        when(pins.findAllById(any())).thenReturn(List.of(
                new work.osmosis.mail.domain.PinnedLabel("m2", List.of("Label_15"), work.osmosis.mail.domain.PinnedLabel.OWNER)));
        Model model = new Model();
        model.addFilters(List.of(new GmailClient.Filter("g-orders", "amazon.nl", null, null, null, List.of("Label_20"),
                List.of(), null)), java.util.Map.of("Label_15", "Jobs/Northwind", "Label_20", "Orders"));
        Sorter sorter = new Sorter(gmail, null, null, null, null, null, new Leader("jdbc:h2:mem:test", "", ""), made, seen,
                mock(KnownLabelRepository.class), mock(SettingRepository.class), pins, Duration.ofHours(12), 25);
        java.lang.reflect.Field f = Sorter.class.getDeclaredField("model");
        f.setAccessible(true);
        f.set(sorter, model);

        MadeFilter moved = sorter.move(5L, "Label_20");

        verify(gmail).modify(List.of("m1", "m3"), Set.of("Label_20"), List.of());
        assertEquals(2, moved.getChangedCount());
    }
}
