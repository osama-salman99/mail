package work.osmosis.mailsorter.sort;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import work.osmosis.mailsorter.gmail.GmailClient.Filter;

class ClassifierTest {

    private static final String ORDERS = "Label_1";
    private static final String BANK = "Label_2";
    private static final String SOUTHBANK = "Label_3";
    private static final String MISC = "Label_4";
    private static final String UBER = "Label_5";
    private static final String OTHER = "Label_6";
    private static final Map<String, String> LABELS = Map.of(ORDERS, "Orders", BANK, "Bank");
    /** Shaped like a real mailbox: groups with children, and an Other. */
    private static final Map<String, String> NESTED = Map.of(ORDERS, "Orders", BANK, "Banking",
            SOUTHBANK, "Banking/Southbank", MISC, "Miscellaneous", UBER, "Miscellaneous/Uber", OTHER, "Other");

    private static Filter fromFilter(String from, String label, String... remove) {
        return new Filter("f-" + from, from, null, null, null, List.of(label), List.of(remove), null);
    }

    private static Classifier classifier(Model model) {
        return new Classifier(model, Set.of());
    }

    @Test
    void amazonDeFollowsTheAmazonNlFilter() {
        Model model = new Model();
        model.addFilters(List.of(fromFilter("amazon.nl", ORDERS, "INBOX")), LABELS);

        var d = classifier(model).decide(Sender.parse("Amazon.de <versand@amazon.de>"), "Ihre Bestellung");

        assertTrue(d.file(), d.reason());
        assertEquals(ORDERS, d.labelId());
        assertEquals("amazon.de", d.from());
        assertEquals(Classifier.Scope.SITE, d.scope());
        assertEquals(List.of("INBOX"), d.template().removeLabelIds(), "copies the amazon.nl filter's actions");
    }

    @Test
    void aFriendOnGmailNeverGetsASiteFilterOrALabelOfTheirOwn() {
        Model model = new Model();
        model.addFilters(List.of(fromFilter("amazon.nl", ORDERS)), NESTED);

        var d = classifier(model).decide(Sender.parse("Friend <friend@gmail.com>"), "dinner on friday");

        assertTrue(d.file(), "nothing is left without a label");
        assertEquals(OTHER, d.labelId());
        assertEquals("friend@gmail.com", d.from(), "never all of gmail.com");
        assertNull(d.newLabel());
    }

    @Test
    void northbankGetsItsOwnLabelBesideTheClosestBank() {
        Model model = new Model();
        model.addFilters(List.of(fromFilter("southbank.example", SOUTHBANK), fromFilter("amazon.nl", ORDERS)), NESTED);
        for (int i = 0; i < 20; i++) {
            model.addSample(SOUTHBANK, Sender.parse("Southbank <no-reply@southbank.example>"), "your statement and card payment");
            model.addSample(ORDERS, Sender.parse("Amazon <ship@amazon.nl>"), "your order has shipped");
        }

        var d = classifier(model).decide(Sender.parse("Northbank <no-reply@northbank.example>"), "your monthly statement card payment");

        assertTrue(d.file(), d.reason());
        assertEquals("Banking/Northbank", d.newLabel(), d.reason());
        assertEquals("northbank.example", d.from());
    }

    @Test
    void aSenderLikeSeveralBanksAtOnceGoesUnderBanking() {
        String eastbank = "Label_7";
        String payco = "Label_8";
        Map<String, String> labels = new java.util.HashMap<>(NESTED);
        labels.put(eastbank, "Banking/Eastbank");
        labels.put(payco, "Banking/Payco");
        Model model = new Model();
        model.addFilters(List.of(fromFilter("southbank.example", SOUTHBANK), fromFilter("eastbank.example", eastbank),
                fromFilter("payco.example", payco), fromFilter("amazon.nl", ORDERS)), labels);
        for (int i = 0; i < 20; i++) {
            model.addSample(SOUTHBANK, Sender.parse("Southbank <no-reply@southbank.example>"), "your statement is ready");
            model.addSample(eastbank, Sender.parse("Eastbank <info@eastbank.example>"), "your statement is ready");
            model.addSample(payco, Sender.parse("Payco <service@payco.example>"), "your statement is ready");
            model.addSample(ORDERS, Sender.parse("Amazon <ship@amazon.nl>"), "your order has shipped");
        }

        var d = classifier(model).decide(Sender.parse("Northbank <no-reply@northbank.example>"), "your statement is ready");

        assertEquals("Banking/Northbank", d.newLabel(), d.reason());
        assertTrue(d.reason().contains("Banking labels"), d.reason());
    }

    @Test
    void aSenderLikeNothingGoesUnderMiscellaneous() {
        Model model = new Model();
        model.addFilters(List.of(fromFilter("amazon.nl", ORDERS)), NESTED);

        var d = classifier(model).decide(Sender.parse("Fittrack <hello@fittrack.example>"), "zzz qqq");

        assertEquals("Miscellaneous/Fittrack", d.newLabel(), d.reason());
    }

    @Test
    void aHandMadeLabelWithTheSendersNameIsUsed() {
        Model model = new Model();
        model.addFilters(List.of(), NESTED);

        var d = classifier(model).decide(Sender.parse("Uber Receipts <noreply@uber.com>"), "your trip");

        assertTrue(d.file());
        assertEquals(UBER, d.labelId());
        assertNull(d.newLabel());
    }

    @Test
    void theNewLabelIsSpelledTheWayTheSenderSpellsItself() {
        assertEquals("Payco", Classifier.displayName(Sender.parse("Payco <service@payco.example>")));
        assertEquals("Northbank", Classifier.displayName(Sender.parse("no-reply@northbank.example")));
    }

    @Test
    void aSplitSiteFilesOnlyThisAddressUnderTheMostCommonLabel() {
        Model model = new Model();
        model.addFilters(List.of(), LABELS);
        model.labelNames.putAll(LABELS);
        model.addSample(ORDERS, Sender.parse("a@shop.example"), "order");
        model.addSample(ORDERS, Sender.parse("d@shop.example"), "order");
        model.addSample(BANK, Sender.parse("b@shop.example"), "statement");

        var d = classifier(model).decide(Sender.parse("c@shop.example"), "hello");

        assertTrue(d.file(), d.reason());
        assertEquals(ORDERS, d.labelId());
        assertEquals("c@shop.example", d.from(), "only this address, not the whole split site");
        assertTrue(d.reason().contains("split"), d.reason());
    }

    @Test
    void anAddressFiledApartFromItsSiteGetsAnAddressFilter() {
        Model model = new Model();
        model.addFilters(List.of(fromFilter("alerts@bank.example", BANK), fromFilter("bank.example", ORDERS)), LABELS);
        model.addSample(BANK, Sender.parse("alerts@bank.example"), "x");

        var d = classifier(model).decide(Sender.parse("alerts@bank.example"), "Balance");

        assertTrue(d.file(), d.reason());
        assertEquals(BANK, d.labelId());
        assertEquals("alerts@bank.example", d.from());
    }

    @Test
    void anUndoneCriterionIsNotMadeAgain() {
        Model model = new Model();
        model.addFilters(List.of(fromFilter("amazon.nl", ORDERS)), LABELS);

        var d = new Classifier(model, Set.of("amazon.de")).decide(Sender.parse("x@amazon.de"), "Bestellung");

        assertFalse(d.file());
    }

    @Test
    void onlySenderOnlyFiltersCountAsSenderEvidence() {
        assertEquals(List.of("amazon.nl"), Model.sendersOnly(fromFilter("amazon.nl", ORDERS)));
        assertEquals(List.of("a.com", "b.com"),
                Model.sendersOnly(new Filter("x", "a.com OR b.com", null, null, null, List.of(ORDERS), List.of(), null)));
        assertNull(Model.sendersOnly(new Filter("x", "amazon.nl", null, "invoice", null, List.of(ORDERS), List.of(), null)));
        assertNull(Model.sendersOnly(new Filter("x", null, null, null, "from:amazon.nl invoice", List.of(ORDERS), List.of(), null)));
    }
}
