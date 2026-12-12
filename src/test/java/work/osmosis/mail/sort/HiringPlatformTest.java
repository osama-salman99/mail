package work.osmosis.mail.sort;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class HiringPlatformTest {

    private static final Sender GREENHOUSE = Sender.parse("Greenhouse <no-reply@us.greenhouse-mail.io>");

    private static String company(String subject) {
        return HiringPlatform.company(GREENHOUSE, subject);
    }

    @Test
    void readsTheCompanyFromCommonSubjects() {
        assertEquals("Initech", company("Thank you for applying to Initech"));
        assertEquals("Hooli", company("Security code for your application to Hooli"));
        assertEquals("Umbrella", company("Yes, you applied to Umbrella!"));
        assertEquals("Acme Studios", company("Regarding your application to Acme Studios!"));
        assertEquals("Acme Studios", company("GDPR Notification from Acme Studios"));
        assertEquals("Globex", company("Globex: Update on your job application for Software Engineer"));
    }

    @Test
    void readsOtherCommonShapes() {
        assertEquals("Hooli", company("Thank you for your interest in Hooli"));
        assertEquals("Soylent", company("Your application to Soylent for Backend Engineer"));
        assertEquals("Umbrella", company("Thanks for applying to the Java Developer role at Umbrella"));
        assertEquals("Hooli", company("Hooli.io referral job link"), "a site's ending is not part of the name");
    }

    @Test
    void aSubjectNamingNoCompanyGivesNone() {
        assertNull(company("We want to know what you think"));
        assertNull(company(null));
    }

    @Test
    void falsBackToTheSendersNameButNotThePlatformsOwn() {
        assertEquals("Initech", HiringPlatform.company(Sender.parse("Initech Recruiting <no-reply@hire.lever.co>"), "Hello"));
        assertNull(HiringPlatform.company(GREENHOUSE, "Hello"));
    }

    @Test
    void readsTheCompanyFromTheNameOnAHackerRankSupportAddress() {
        Sender hackerRank = Sender.parse("Soylent <support@hackerrankforwork.com>");
        assertTrue(HiringPlatform.isOne(hackerRank));
        assertEquals("Soylent", HiringPlatform.company(hackerRank,
                "Your HackerRank Java Software Engineer Test Invitation"));
    }

    @Test
    void readsTheCompanyFromAHomerunAddressThatSpellsItsName() {
        Sender homerun = Sender.parse("Fabrikam <fabrikam@emails.homerun.co>");
        assertTrue(HiringPlatform.isOne(homerun));
        assertEquals("Fabrikam", HiringPlatform.company(homerun, "Thanks for your application"));
        assertNull(HiringPlatform.company(Sender.parse("Jane Doe <jane@emails.homerun.co>"), "Thanks for your application"),
                "a person's own address still does not name the company");
    }

    @Test
    void readsTheCompanyFromAnIcimsReferralSentByARecruiter() {
        Sender recruiter = Sender.parse("\"Sam Taylor\" <workingatwonka+autoreply@talent.icims.eu>");
        assertTrue(HiringPlatform.isOne(recruiter), "icims.eu is iCIMS too");
        assertEquals("Wonka", HiringPlatform.company(recruiter,
                "Your action needed: Wonka referral job link - Software Engineer"));
        assertNull(HiringPlatform.company(recruiter, "Hello"), "the recruiter's own name is not the company");
    }

    @Test
    void readsTheCompanyFromATeamtailorRecruiterOnTheCompanysSubdomain() {
        Sender recruiter = Sender.parse("Alex Morgan - Aperture <alex.morgan@aperture.teamtailor-mail.com>");
        assertTrue(HiringPlatform.isOne(recruiter));
        assertEquals("Aperture", HiringPlatform.company(recruiter, "Aperture - We've got it!"));
        assertEquals("Aperture", HiringPlatform.company(recruiter, "Hello"));
        assertNull(HiringPlatform.company(Sender.parse("Alex Morgan - Recruiter <alex@aperture.teamtailor-mail.com>"),
                "Hello"), "a job title after the dash is not the company");
    }

    @Test
    void readsTheCompanyACodingTestIsSentFor() {
        Sender codility = Sender.parse("Globex via Codility <robot@codility.com>");
        assertTrue(HiringPlatform.isOne(codility), "Codility sets tests for many companies");
        assertEquals("Globex", HiringPlatform.company(codility, "Globex Take Home Test"));
        assertTrue(HiringPlatform.isOne(Sender.parse("support@hackerrankforwork.com")));
    }

    @Test
    void hibobWritesForWhicheverCompanyIsHiring() {
        Sender bob = Sender.parse("No-reply (via Bob) <no-reply@hibob.com>");
        assertTrue(HiringPlatform.isOne(bob));
        assertEquals("Vandelay", HiringPlatform.company(bob, "Your application to Vandelay was received"));
        assertNull(HiringPlatform.company(bob, "Your payslip is ready"), "Bob is the platform, not the company");
    }

    @Test
    void aSubjectSayingWhatHappenedEndsTheCompanysName() {
        Sender s = Sender.parse("no-reply@hire.lever.co");
        assertEquals("Vandelay", HiringPlatform.company(s, "Your application to Vandelay has been received"));
        assertEquals("Soylent", HiringPlatform.company(s, "Your application at Soylent is being reviewed"));
    }

    @Test
    void readsTheCompanyWorkdayWritesFor() {
        Sender workday = Sender.parse("Workday - BigCityTrains <trains@myworkday.com>");
        assertEquals("BigCityTrains", HiringPlatform.company(workday,
                "Thank you for applying for Backend Developer"));
        assertNull(HiringPlatform.company(Sender.parse("Workday <trains@myworkday.com>"), "Hello"));
    }

    @Test
    void aRecruitmentTeamsNameBeatsASubjectThatOpensWithSomethingElse() {
        Sender ashby = Sender.parse("Tyrell Recruitment Team <no-reply@ashbyhq.com>");
        assertEquals("Tyrell", HiringPlatform.company(ashby, "Reminder: Your Upcoming Interview with Tyrell"));
        assertEquals("Tyrell", HiringPlatform.company(ashby, "Backend Developer - Application Confirmation"));
    }

    @Test
    void aJobTitleIsNoCompany() {
        assertNull(company("Backend Developer - Application Confirmation"));
        assertNull(company("Reminder: Your Upcoming Interview"));
        assertEquals("Contoso", HiringPlatform.company(Sender.parse("\"workday.do-not-reply contoso\" <x@myworkday.com>"),
                "Thank You for Applying to Contoso Software Engineer"));
    }

    @Test
    void recruiteeWritesFromSeveralDomainsWithTheCompanyBeforeTheSlash() {
        Sender nakatomi = Sender.parse("\"Nakatomi/Software Engineer\" <job.abc.nakatomi@recruitee-mail.com>");
        assertTrue(HiringPlatform.isOne(nakatomi));
        assertTrue(HiringPlatform.isOne(Sender.parse("x@recruitee-mailbox.com")));
        assertTrue(HiringPlatform.isOne(Sender.parse("x@recruitee-inbox.com")));
        assertEquals("Nakatomi", HiringPlatform.company(nakatomi, "Thank you for your application at Nakatomi - Software Engineer"));
        assertEquals("Black Mesa", HiringPlatform.company(
                Sender.parse("\"Black Mesa/Backend Developer\" <job.x@recruitee-mail.com>"),
                "Backend Developer - Confirmation of your application"));
    }
}
