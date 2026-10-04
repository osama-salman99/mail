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
    private static final Map<String, String> LABELS = Map.of(ORDERS, "Orders", BANK, "Bank");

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
    void aFriendOnGmailIsNeverFiledByWords() {
        Model model = new Model();
        model.addFilters(List.of(fromFilter("amazon.nl", ORDERS)), LABELS);
        for (int i = 0; i < 30; i++) {
            model.addSample(ORDERS, Sender.parse("shop" + i + "@store" + i + ".com"), "your package has shipped");
        }

        var d = classifier(model).decide(Sender.parse("Friend <friend@gmail.com>"), "your package has shipped");

        assertFalse(d.file(), "a personal mailbox is left alone");
    }

    @Test
    void aSplitSiteIsLeftAlone() {
        Model model = new Model();
        model.addFilters(List.of(), LABELS);
        model.labelNames.putAll(LABELS);
        model.addSample(ORDERS, Sender.parse("a@shop.example"), "order");
        model.addSample(BANK, Sender.parse("b@shop.example"), "statement");

        var d = classifier(model).decide(Sender.parse("c@shop.example"), "hello");

        assertFalse(d.file());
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
