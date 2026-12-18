package work.osmosis.mail.sort;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import work.osmosis.mail.gmail.GmailClient.Filter;

class ClassifierTest {

    private static final String ORDERS = "Label_1";
    private static final String BANK = "Label_2";
    private static final String SOUTHBANK = "Label_3";
    private static final String MISC = "Label_4";
    private static final String UBER = "Label_5";
    private static final String OTHER = "Label_6";
    private static final Map<String, String> LABELS = Map.of(ORDERS, "Orders", BANK, "Bank");
    /** Groups with children, and an Other. */
    private static final Map<String, String> NESTED = Map.of(ORDERS, "Orders", BANK, "Banking",
            SOUTHBANK, "Banking/Southbank", MISC, "Miscellaneous", UBER, "Miscellaneous/Uber", OTHER, "Other");

    private static Filter fromFilter(String from, String label, String... remove) {
        return new Filter("f-" + from, from, null, null, null, List.of(label), List.of(remove), null);
    }

    /** A mailbox whose job mail is kept under Jobs. */
    static final Guidance GROUPS = new Guidance("Jobs", "Other", Guidance.DEFAULT_SENDERS, Guidance.DEFAULT_EMAILS);

    private static Classifier classifier(Model model) {
        return new Classifier(model, Set.of(), GROUPS);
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
        Sender sender = Sender.parse("Shop <noreply@shop.app>");
        var asked = c.decide(sender, "123456 is your Shop login code");

        var d = c.fromAdvice(asked, sender, new LabelAdvisor.Advice("orders", null, "Shopify's order-tracking app."));

        assertTrue(d.file(), d.reason());
        assertEquals(ORDERS, d.labelId());
        assertNull(d.newLabel());
        assertEquals("shop.app", d.from());
        assertEquals(List.of("INBOX"), d.template().removeLabelIds());
        assertEquals("Claude: Shopify's order-tracking app. Goes under Orders. Mail about a job is left out.", d.reason());
    }

    @Test
    void aNewLabelFromClaudeCopiesItsSiblingsActionsButNotTheirLabel() {
        Model model = new Model();
        model.addFilters(List.of(fromFilter("southbank.example", SOUTHBANK, "INBOX")), NESTED);
        Classifier c = classifier(model);
        Sender sender = Sender.parse("Northbank <no-reply@northbank.example>");
        var asked = c.decide(sender, "Your statement");

        var d = c.fromAdvice(asked, sender, brandNew("Banking / Northbank"));

        assertTrue(d.file(), d.reason());
        assertNull(d.labelId());
        assertEquals("Banking/Northbank", d.newLabel());
        assertEquals("NEW_LABEL", d.method(), "a company's label: it gets the company's colour");
        assertEquals(List.of(), d.template().addLabelIds());
        assertEquals(List.of("INBOX"), d.template().removeLabelIds());
    }

    @Test
    void aPersonalMailboxIsLabelledOneEmailAtATime() {
        // One calendar reply would make a lasting rule for a friend: all they ever write would go to Events.
        Model model = new Model();
        model.addFilters(List.of(), NESTED);

        var d = classifier(model).decide(Sender.parse("Friend <friend@gmail.com>"), "dinner on friday");

        assertTrue(d.isAlone(), d.reason());
        assertFalse(d.file());
        assertNull(d.from(), "no rule, so no sender to make one for");
    }

    @Test
    void anEmailLabelledAloneIsNoReasonForARuleOnTheNext() {
        // The label an email got on its own comes back as a sample at the next relearn.
        Model model = new Model();
        model.addFilters(List.of(), NESTED);
        model.addSample("Label_1", Sender.parse("Friend <friend@gmail.com>"));

        var d = classifier(model).decide(Sender.parse("Friend <friend@gmail.com>"), "dinner on friday");

        assertTrue(d.isAlone(), d.reason());
    }

    @Test
    void aPersonalMailboxYouFiledYourselfKeepsItsRule() {
        Model model = new Model();
        model.addFilters(List.of(fromFilter("friend@gmail.com", "L_OTHER")), Map.of("L_OTHER", "Family"));

        var d = classifier(model).decide(Sender.parse("Friend <friend@gmail.com>"), "dinner on friday");

        assertTrue(d.file(), d.reason());
        assertEquals("friend@gmail.com", d.from());
    }

    @Test
    void aSharedServiceStillGetsARuleForItsAddress() {
        Model model = new Model();
        model.addFilters(List.of(), NESTED);
        Classifier c = classifier(model);
        Sender sender = Sender.parse("Stripe <receipts@stripe.com>");
        var asked = c.decide(sender, "Your receipt");

        var d = c.fromAdvice(asked, sender, brandNew("Banking/Stripe"));

        assertTrue(d.file(), d.reason());
        assertEquals(OTHER, d.labelId());
        assertEquals("receipts@stripe.com", d.from(), "never all of stripe.com");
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
        Sender sender = Sender.parse("Homely Lettings <rentals@homelylettings.example>");
        var asked = c.decide(sender, "Sorry, the flat went to someone else");

        assertEquals("Label_8", c.fromAdvice(asked, sender, existing("Home/Housing/Search")).labelId());
    }

    @Test
    void aNewLabelNamedLikeOneYouMadeIsThatLabel() {
        Model model = new Model();
        model.addFilters(List.of(), NESTED);
        Classifier c = classifier(model);
        Sender sender = Sender.parse("Uber Receipts <noreply@uber.com>");
        var asked = c.decide(sender, "your trip");

        var d = c.fromAdvice(asked, sender, brandNew("Transport/Uber"));

        assertEquals(UBER, d.labelId(), d.reason());
        assertNull(d.newLabel());
    }

    @Test
    void hrMailNamingItsCompanyOnlyInCcGoesUnderThatCompanysJobLabel() {
        // An HR notice from Bob named its company only in Cc, and could be guessed into Bob's other company.
        Model model = new Model();
        model.addFilters(List.of(), Map.of("Label_8", "Jobs/Vandelay", "Label_9", "Jobs/Aperture"));
        Sender bob = Sender.parse("\"Robin (via Bob)\" <no-reply@hibob.com>");

        var d = classifier(model).decide(bob, "Action required: update your details",
                List.of("me@gmail.com", "people@aperture.example", "reply@hibob.com"));

        assertTrue(d.file(), d.reason());
        assertEquals("Label_9", d.labelId());
        assertEquals("hibob.com", d.from());
        assertEquals("\"Aperture\"", d.query());
        // Copied only to a mailbox provider or the platform itself: nothing names the company.
        assertTrue(classifier(model).decide(bob, "Action required: update your details", List.of("me@gmail.com", "x@hibob.com")).isGap());
    }

    @Test
    void aCompanysJobLabelForAServiceThatWritesForOthersTakesOnlyMailNamingTheCompany() {
        // A signing service sends one employer's contract: without the name, anyone's signing request would land there.
        Map<String, String> labels = Map.of("Label_9", "Jobs/Aperture");
        Model model = new Model();
        model.addFilters(List.of(), labels);
        Classifier c = classifier(model);
        Sender sender = Sender.parse("Inksign <noreply@inksign.example>");
        var asked = c.decide(sender, "Document waiting for your signature");

        var d = c.fromAdvice(asked, sender, existing("Jobs/Aperture"));

        assertTrue(d.file(), d.reason());
        assertEquals("Label_9", d.labelId());
        assertEquals("\"Aperture\"", d.query());
    }

    @Test
    void aCompanysOwnAddressNeedsNoName() {
        Model model = new Model();
        model.addFilters(List.of(), Map.of());
        Classifier c = classifier(model);
        Sender sender = Sender.parse("Kim <kim@tyrell.example>");
        var asked = c.decide(sender, "Introductory call with Tyrell");

        var d = c.fromAdvice(asked, sender, brandNew("Jobs/Tyrell"));

        assertTrue(d.file(), d.reason());
        assertNull(d.query());
        assertEquals("kim@tyrell.example", d.from());
    }

    @Test
    void recruiteeMailForAnotherCompanyIsNotFiledWithTheFirstOne() {
        // Two companies both write from recruitee-mail.com: the second must not land in the first one's label.
        Map<String, String> labels = Map.of("Label_9", "Jobs/The Black Mesa");
        Model model = new Model();
        model.addFilters(List.of(new Filter("f-ic", "job.ic@recruitee-mail.com", null, null, null,
                List.of("Label_9"), List.of(), null)), labels);
        Sender nakatomi = Sender.parse("\"Nakatomi/Software Engineer\" <job.nakatomi@recruitee-mail.com>");

        var d = classifier(model).decide(nakatomi, "Thank you for your application at Nakatomi - Software Engineer");

        assertTrue(d.file(), d.reason());
        assertNull(d.labelId());
        assertEquals("Jobs/Nakatomi", d.newLabel());
        assertEquals("\"Nakatomi\"", d.query());
        var inner = classifier(model).decide(Sender.parse("\"Black Mesa/Backend Developer\" <job.ic2@recruitee-mail.com>"),
                "Backend Developer - Confirmation of your application");
        assertEquals("Label_9", inner.labelId(), inner.reason());
    }

    @Test
    void noAnswerFromClaudeLeavesTheSenderForNextTime() {
        Model model = new Model();
        model.addFilters(List.of(), NESTED);
        Classifier c = classifier(model);
        Sender sender = Sender.parse("x@fittrack.example");
        var asked = c.decide(sender, "zzz");

        assertFalse(c.fromAdvice(asked, sender, null).file());
        assertFalse(c.fromAdvice(asked, sender, new LabelAdvisor.Advice(null, null, "unsure")).file());
    }

    @Test
    void anUndoneNewSenderIsNotAskedAbout() {
        Model model = new Model();
        model.addFilters(List.of(), NESTED);

        var d = new Classifier(model, Set.of("fittrack.example"), GROUPS).decide(Sender.parse("x@fittrack.example"), "zzz");

        assertFalse(d.file());
        assertFalse(Classifier.ASK.equals(d.method()));
    }

    @Test
    void aSplitSiteFilesOnlyThisAddressUnderTheMostCommonLabel() {
        Model model = new Model();
        model.addFilters(List.of(fromFilter("a@shop.example", ORDERS), fromFilter("d@shop.example", ORDERS),
                fromFilter("b@shop.example", BANK)), LABELS);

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

        var d = classifier(model).decide(Sender.parse("alerts@bank.example"), "Balance");

        assertTrue(d.file(), d.reason());
        assertEquals(BANK, d.labelId());
        assertEquals("alerts@bank.example", d.from());
    }

    @Test
    void mailAlreadyUnderALabelDecidesNothingOnlyFiltersDo() {
        // Which messages get sampled changes with every new email; a decision resting on them would change too.
        Model model = new Model();
        model.addFilters(List.of(fromFilter("amazon.nl", ORDERS)), LABELS);
        for (int i = 0; i < 5; i++) {
            model.addSample(BANK, Sender.parse("news" + i + "@shop.example"));
        }

        var d = classifier(model).decide(Sender.parse("offers@shop.example"), "hello");

        assertEquals(Classifier.ASK, d.method(), d.reason());
        assertFalse(d.file());
    }

    @Test
    void labelsWithEqualEvidenceGiveTheSameAnswerEveryTime() {
        // Many label ids, so a hash map's order would differ between them; the name that sorts first wins.
        for (int i = 0; i < 40; i++) {
            String first = "Label_" + (100 + i);
            String second = "Label_" + (900 - i * 7);
            Map<String, String> labels = Map.of(first, "Zebra", second, "Apple");
            Model model = new Model();
            model.addFilters(List.of(fromFilter("a@shop.example", first), fromFilter("b@shop.example", second)), labels);

            var d = classifier(model).decide(Sender.parse("c@shop.example"), "hello");

            assertTrue(d.file(), d.reason());
            assertEquals(second, d.labelId(), "Apple before Zebra, whatever their ids");
        }
    }

    @Test
    void theOrderGmailListsFiltersInChangesNothing() {
        var one = new Filter("f-1", "amazon.nl", null, null, null, List.of(ORDERS), List.of("INBOX"), null);
        var two = new Filter("f-2", "amazon.com", null, null, null, List.of(ORDERS), List.of(), "x@forward.example");
        Model forward = new Model();
        forward.addFilters(List.of(one, two), LABELS);
        Model backward = new Model();
        backward.addFilters(List.of(two, one), LABELS);

        var a = classifier(forward).decide(Sender.parse("x@amazon.de"), "Bestellung");
        var b = classifier(backward).decide(Sender.parse("x@amazon.de"), "Bestellung");

        assertEquals(a, b);
    }

    @Test
    void anUndoneCriterionIsNotMadeAgain() {
        Model model = new Model();
        model.addFilters(List.of(fromFilter("amazon.nl", ORDERS)), LABELS);

        var d = new Classifier(model, Set.of("amazon.de"), GROUPS).decide(Sender.parse("x@amazon.de"), "Bestellung");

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
        var d = new Classifier(greenhouseFiledUnderGlobex(), Set.of("no-reply@us.greenhouse-mail.io"), GROUPS)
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
        var noCompany = classifier(greenhouseFiledUnderGlobex()).decide(GREENHOUSE, "We want to know what you think");
        assertFalse(noCompany.file());
        assertTrue(noCompany.isGap(), "no rule covers it: Claude labels it and the rules are looked at");
        var d = new Classifier(greenhouseFiledUnderGlobex(), Set.of("greenhouse-mail.io \"Initech\""), GROUPS)
                .decide(GREENHOUSE, "Thank you for applying to Initech");
        assertFalse(d.file(), d.reason());
        assertFalse(d.isGap(), "undone on purpose: left as it is");
    }

    private static final String BOOKS = "Label_13";
    private static final String GLOBEX_STREAMING = "Label_14";
    /** Companies that hire, and the same companies as services. */
    private static final Map<String, String> BOTH = Map.of(JOBS, "Jobs", GLOBEX, "Jobs/Globex", ORDERS, "Orders",
            BOOKS, "Reading/Books", GLOBEX_STREAMING, "Entertainment/Globex", OTHER, "Other");

    @Test
    void aReceiptFromACompanyYouAppliedToIsAskedAboutNotFiledUnderJobs() {
        Model model = new Model();
        model.addFilters(List.of(fromFilter("jane.roe@globex.example", GLOBEX)), BOTH);

        var d = classifier(model).decide(Sender.parse("Globex <billing@globex.example>"), "New episodes this week");

        assertEquals(Classifier.ASK, d.method(), d.reason());
        assertEquals("billing@globex.example", d.from(), "this address alone, not all of globex.example");
        assertEquals(Classifier.Scope.ADDRESS, d.scope());
    }

    @Test
    void aRecruiterAtACompanyFiledAsAServiceIsAskedAbout() {
        Model model = new Model();
        model.addFilters(List.of(fromFilter("wonka.example", BOOKS)), BOTH);

        var d = classifier(model).decide(Sender.parse("Jane Doe <jane.doe@wonka.example>"), "Your interview at Wonka");

        assertEquals(Classifier.ASK, d.method(), d.reason());
        assertEquals("jane.doe@wonka.example", d.from());
    }

    @Test
    void aSiteWithBothKindsOfMailNeverDecidesForANewAddress() {
        Model model = new Model();
        model.addFilters(List.of(fromFilter("ta@globex.example", GLOBEX), fromFilter("transactional.globex.example", GLOBEX_STREAMING),
                fromFilter("go@globex.example", GLOBEX_STREAMING)), BOTH);

        var d = classifier(model).decide(Sender.parse("Globex <members@globex.example>"), "Your Globex subscription renews soon");

        assertEquals(Classifier.ASK, d.method(), d.reason());
        assertEquals("members@globex.example", d.from());
    }

    @Test
    void sameKindMailStillFollowsTheSiteFilterButLeavesJobMailOut() {
        Model model = new Model();
        model.addFilters(List.of(fromFilter("wonka.example", BOOKS)), BOTH);

        var d = classifier(model).decide(Sender.parse("Wonka <noreply@wonka.example>"), "Your book has shipped");

        assertTrue(d.file(), d.reason());
        assertEquals(BOOKS, d.labelId());
        assertEquals("wonka.example", d.from());
        assertEquals(Classifier.NOT_JOB_MAIL, d.query());
    }

    @Test
    void claudesJobLabelCoversOnlyTheRecruitersAddress() {
        // A job label's filter for all of wayne.example would take the company's other mail with it.
        Model model = new Model();
        model.addFilters(List.of(), BOTH);
        Classifier c = classifier(model);
        Sender sender = Sender.parse("Wayne Recruiting <recruiting@wayne.example>");
        var asked = c.decide(sender, "Thank you for applying");

        var d = c.fromAdvice(asked, sender, brandNew("Jobs/Wayne"));

        assertTrue(d.file(), d.reason());
        assertEquals("Jobs/Wayne", d.newLabel());
        assertEquals("NEW_LABEL", d.method(), "still a company's label, with its colour");
        assertEquals("recruiting@wayne.example", d.from());
        assertEquals(Classifier.Scope.ADDRESS, d.scope());
    }

    @Test
    void aHiringOnlyDomainKeepsItsWholeDomainFilter() {
        Model model = new Model();
        model.addFilters(List.of(), BOTH);
        Classifier c = classifier(model);
        Sender sender = Sender.parse("Massive <no-reply@hiring.massive.example>");
        var asked = c.decide(sender, "We got your application");

        var d = c.fromAdvice(asked, sender, brandNew("Jobs/Massive"));

        assertEquals("hiring.massive.example", d.from(), "never all of massive.example");
    }

    @Test
    void claudesServiceLabelForANewAddressOfABothKindsSiteIsKeptNotTurnedIntoOtherOrJobs() {
        Map<String, String> labels = Map.of(JOBS, "Jobs", GLOBEX, "Jobs/Globex", OTHER, "Other");
        Model model = new Model();
        model.addFilters(List.of(fromFilter("ta@globex.example", GLOBEX)), labels);
        Classifier c = classifier(model);
        Sender sender = Sender.parse("Globex <billing@globex.example>");
        var asked = c.decide(sender, "Your monthly receipt");

        var d = c.fromAdvice(asked, sender, brandNew("Streaming/Globex"));

        assertNull(d.labelId(), "not Jobs/Globex, though the last part matches");
        assertEquals("Streaming/Globex", d.newLabel(), d.reason());
        assertEquals("NEW_LABEL", d.method());
        assertEquals("billing@globex.example", d.from());
        assertNull(d.query(), "one address needs no exclusion");
    }

    @Test
    void aFilterThatOnlyLeavesSomeMailOutStillCountsAsSenderEvidence() {
        assertEquals(List.of("wonka.example"), Model.sendersOnly(
                new Filter("x", "wonka.example", null, null, Classifier.NOT_JOB_MAIL, List.of(BOOKS), List.of(), null)));
    }

    @Test
    void everySubjectTheExclusionKeepsOutLooksLikeJobMail() {
        // Otherwise the sorter would see that mail, file it by the site again, and make the same filter twice.
        Sender anyone = Sender.parse("x@shop.example");
        for (String word : Classifier.JOB_WORDS) {
            assertTrue(Classifier.looksLikeJobMail(anyone, "Re: " + word + " update"), word);
        }
        assertFalse(Classifier.looksLikeJobMail(anyone, "New episodes this week"));
    }

    @Test
    void aCompanysOwnJobMailGoesToTheLabelItsApplicationAlreadyHas() {
        // careers@ must not go to Jobs/Uncategorized once Jobs/Blue Sun exists.
        Model model = new Model();
        model.addFilters(List.of(), Map.of("L1", "Jobs/Blue Sun", "L2", "Jobs/Uncategorized"));
        Classifier c = classifier(model);

        var d = c.decide(Sender.parse("Careers <careers@bluesun.example>"), "Thank you for your application | Blue Sun");

        assertTrue(d.file(), d.reason());
        assertEquals("L1", d.labelId());
        assertEquals("careers@bluesun.example", d.from(), "the company may also send mail that is not about a job");
        assertEquals(Classifier.Scope.ADDRESS, d.scope());
    }

    @Test
    void aCompanysOtherMailIsNotPulledIntoItsJobLabel() {
        Model model = new Model();
        model.addFilters(List.of(), Map.of("L1", "Jobs/Umbrella"));
        Classifier c = classifier(model);

        assertFalse(c.decide(Sender.parse("Umbrella <hello@umbrella.example>"), "Your yoga class starts at 18:00").file());
    }

    @Test
    void withoutAJobGroupJobMailIsNotKeptApart() {
        Model model = new Model();
        model.addFilters(List.of(fromFilter("wonka.example", BOOKS)), BOTH);
        Classifier none = new Classifier(model, Set.of(), Guidance.DEFAULT);

        var site = none.decide(Sender.parse("Wonka <noreply@wonka.example>"), "Your book has shipped");
        assertTrue(site.file(), site.reason());
        assertNull(site.query(), "no job exclusion on the site filter");
        var recruiter = none.decide(Sender.parse("Jane Doe <jane.doe@wonka.example>"), "Your interview at Wonka");
        assertEquals(BOOKS, recruiter.labelId(), "the site's filter decides: job mail is not told apart");
        assertTrue(none.decide(GREENHOUSE, "Thank you for applying to Initech").isGap(),
                "a hiring platform's mail has no group to go under: Claude labels it alone");
    }

    @Test
    void aPersonWithNoFittingLabelGoesWhereTheDatabaseSays() {
        Model model = new Model();
        model.addFilters(List.of(), Map.of("L1", "People"));
        Classifier c = new Classifier(model, Set.of(), new Guidance("", "People", "", ""));
        Sender stripe = Sender.parse("Stripe <receipts@stripe.com>");

        var d = c.fromAdvice(c.decide(stripe, "Your receipt"), stripe, brandNew("Banking/Stripe"));

        assertEquals("L1", d.labelId(), d.reason());
    }

    @Test
    void aCompanyWrittenAsOneWordFindsItsLabelWrittenAsThree() {
        Model model = new Model();
        model.addFilters(List.of(), Map.of("L1", "Jobs/Big City Trains"));

        var d = classifier(model).decide(Sender.parse("Workday - BigCityTrains <trains@myworkday.com>"),
                "Thank you for applying");

        assertEquals("L1", d.labelId(), d.reason());
    }
}
