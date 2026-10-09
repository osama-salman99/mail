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

    private static LabelAdvisor.Advice existing(String label) {
        return new LabelAdvisor.Advice(label, null, "because");
    }

    private static LabelAdvisor.Advice brandNew(String label) {
        return new LabelAdvisor.Advice(null, label, "because");
    }

    @Test
    void aSenderNothingIsKnownAboutIsAskedAboutNotGivenAMiscellaneousLabel() {
        Model model = new Model();
        model.addFilters(List.of(fromFilter("amazon.nl", ORDERS)), NESTED);

        var d = classifier(model).decide(Sender.parse("Shop <noreply@shop.app>"), "123456 is your Shop login code");

        assertEquals(Classifier.ASK, d.method(), d.reason());
        assertFalse(d.file());
        assertNull(d.newLabel());
        assertEquals("shop.app", d.from());
        assertEquals(Classifier.Scope.SITE, d.scope());
    }

    @Test
    void claudesExistingLabelIsUsedWithItsUsualActions() {
        Model model = new Model();
        model.addFilters(List.of(fromFilter("amazon.nl", ORDERS, "INBOX")), NESTED);
        Classifier c = classifier(model);
        var asked = c.decide(Sender.parse("Shop <noreply@shop.app>"), "123456 is your Shop login code");

        var d = c.fromAdvice(asked, new LabelAdvisor.Advice("orders", null, "Shopify's order-tracking app."));

        assertTrue(d.file(), d.reason());
        assertEquals(ORDERS, d.labelId());
        assertNull(d.newLabel());
        assertEquals("shop.app", d.from());
        assertEquals(List.of("INBOX"), d.template().removeLabelIds());
        assertEquals("Claude: Shopify's order-tracking app. Goes under Orders.", d.reason());
    }

    @Test
    void aNewLabelFromClaudeCopiesItsSiblingsActionsButNotTheirLabel() {
        Model model = new Model();
        model.addFilters(List.of(fromFilter("southbank.example", SOUTHBANK, "INBOX")), NESTED);
        Classifier c = classifier(model);
        var asked = c.decide(Sender.parse("Northbank <no-reply@northbank.example>"), "Your statement");

        var d = c.fromAdvice(asked, brandNew("Banking / Northbank"));

        assertTrue(d.file(), d.reason());
        assertNull(d.labelId());
        assertEquals("Banking/Northbank", d.newLabel());
        assertEquals("NEW_LABEL", d.method(), "a company's label: it gets the company's colour");
        assertEquals(List.of(), d.template().addLabelIds());
        assertEquals(List.of("INBOX"), d.template().removeLabelIds());
    }

    @Test
    void aPersonalMailboxNeverGetsALabelOfItsOwn() {
        Model model = new Model();
        model.addFilters(List.of(), NESTED);
        Classifier c = classifier(model);
        var asked = c.decide(Sender.parse("Friend <friend@gmail.com>"), "dinner on friday");

        var d = c.fromAdvice(asked, brandNew("Friends/Friend"));

        assertTrue(d.file(), d.reason());
        assertEquals(OTHER, d.labelId());
        assertEquals("friend@gmail.com", d.from(), "never all of gmail.com");
        assertEquals(Classifier.Scope.ADDRESS, d.scope());
    }

    @Test
    void claudesLabelIsMatchedByItsFullNameBeforeItsLastPart() {
        Map<String, String> labels = new java.util.LinkedHashMap<>();
        labels.put("Label_7", "Jobs/Search");
        labels.put("Label_8", "Home/Housing/Search");
        Model model = new Model();
        model.addFilters(List.of(), labels);
        Classifier c = classifier(model);
        var asked = c.decide(Sender.parse("Homely Lettings <rentals@homelylettings.example>"), "Sorry, the flat went to someone else");

        assertEquals("Label_8", c.fromAdvice(asked, existing("Home/Housing/Search")).labelId());
    }

    @Test
    void aNewLabelNamedLikeOneYouMadeIsThatLabel() {
        Model model = new Model();
        model.addFilters(List.of(), NESTED);
        Classifier c = classifier(model);
        var asked = c.decide(Sender.parse("Uber Receipts <noreply@uber.com>"), "your trip");

        var d = c.fromAdvice(asked, brandNew("Transport/Uber"));

        assertEquals(UBER, d.labelId(), d.reason());
        assertNull(d.newLabel());
    }

    @Test
    void noAnswerFromClaudeLeavesTheSenderForNextTime() {
        Model model = new Model();
        model.addFilters(List.of(), NESTED);
        Classifier c = classifier(model);
        var asked = c.decide(Sender.parse("x@fittrack.example"), "zzz");

        assertFalse(c.fromAdvice(asked, null).file());
        assertFalse(c.fromAdvice(asked, new LabelAdvisor.Advice(null, null, "unsure")).file());
    }

    @Test
    void anUndoneNewSenderIsNotAskedAbout() {
        Model model = new Model();
        model.addFilters(List.of(), NESTED);

        var d = new Classifier(model, Set.of("fittrack.example")).decide(Sender.parse("x@fittrack.example"), "zzz");

        assertFalse(d.file());
        assertFalse(Classifier.ASK.equals(d.method()));
    }

    @Test
    void aSplitSiteFilesOnlyThisAddressUnderTheMostCommonLabel() {
        Model model = new Model();
        model.addFilters(List.of(), LABELS);
        model.labelNames.putAll(LABELS);
        model.addSample(ORDERS, Sender.parse("a@shop.example"));
        model.addSample(ORDERS, Sender.parse("d@shop.example"));
        model.addSample(BANK, Sender.parse("b@shop.example"));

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
        model.addSample(BANK, Sender.parse("alerts@bank.example"));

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

    private static final String JOBS = "Label_10";
    private static final String GLOBEX = "Label_11";
    private static final String ACME = "Label_12";
    private static final String GYM = "Label_15";
    private static final Map<String, String> JOB_LABELS = Map.of(JOBS, "Jobs", GLOBEX, "Jobs/Globex", ACME, "Jobs/Acme",
            GYM, "Fitness/Umbrella");
    private static final Sender GREENHOUSE = Sender.parse("Greenhouse <no-reply@us.greenhouse-mail.io>");

    private static Model greenhouseFiledUnderGlobex() {
        Model model = new Model();
        model.addFilters(List.of(fromFilter("no-reply@us.greenhouse-mail.io", GLOBEX)), JOB_LABELS);
        return model;
    }

    @Test
    void aHiringPlatformsMailIsFiledByTheCompanyNotByWhereMostOfItWent() {
        // Greenhouse mail mostly filed under Globex must not take an Initech application with it.
        var d = new Classifier(greenhouseFiledUnderGlobex(), Set.of("no-reply@us.greenhouse-mail.io"))
                .decide(GREENHOUSE, "Thank you for applying to Initech");

        assertTrue(d.file(), d.reason());
        assertNull(d.labelId());
        assertEquals("Jobs/Initech", d.newLabel());
        assertEquals("greenhouse-mail.io", d.from());
        assertEquals("\"Initech\"", d.query());
    }

    @Test
    void aHiringPlatformsMailGoesUnderTheCompanysExistingJobsLabelOnly() {
        Classifier classifier = classifier(greenhouseFiledUnderGlobex());

        assertEquals(GLOBEX, classifier.decide(GREENHOUSE, "Globex: Update on your job application").labelId());
        assertEquals(ACME, classifier.decide(GREENHOUSE, "GDPR Notification from Acme Studios").labelId());
        // Fitness/Umbrella is the gym membership, not the job.
        assertEquals("Jobs/Umbrella", classifier.decide(GREENHOUSE, "Yes, you applied to Umbrella!").newLabel());
    }

    @Test
    void aHiringPlatformsMailNamingNoCompanyIsLeftAndAnUndoneCompanyStaysUndone() {
        assertFalse(classifier(greenhouseFiledUnderGlobex()).decide(GREENHOUSE, "We want to know what you think").file());
        var d = new Classifier(greenhouseFiledUnderGlobex(), Set.of("greenhouse-mail.io \"Initech\""))
                .decide(GREENHOUSE, "Thank you for applying to Initech");
        assertFalse(d.file(), d.reason());
    }
}
