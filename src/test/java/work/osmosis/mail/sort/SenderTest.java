package work.osmosis.mail.sort;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SenderTest {

    @Test
    void readsNameAddressSiteAndBrand() {
        Sender s = Sender.parse("\"Amazon.de\" <versandbestaetigung@shipping.amazon.de>");
        assertEquals("versandbestaetigung@shipping.amazon.de", s.address());
        assertEquals("Amazon.de", s.name());
        assertEquals("amazon.de", s.site());
        assertEquals("amazon", s.brand());
        assertFalse(s.shared());
    }

    @Test
    void twoPartSuffixesKeepTheWholeSite() {
        Sender s = Sender.parse("orders@amazon.co.uk");
        assertEquals("amazon.co.uk", s.site());
        assertEquals("amazon", s.brand());
    }

    @Test
    void freemailIsShared() {
        assertTrue(Sender.parse("Jan <jan.jansen@gmail.com>").shared());
        assertTrue(Sender.parse("someone@hotmail.nl").shared());
    }

    @Test
    void servicesThatSendForManyUnrelatedCompaniesAreShared() {
        // Stripe sends a restaurant's receipt and a room rental's from the one domain: a filter for
        // stripe.com would file both under the same label.
        assertTrue(Sender.parse("Roomly <receipts+acct_TEST@stripe.com>").shared());
        assertTrue(Sender.parse("store+12345@t.shopifyemail.com").shared());
        assertTrue(Sender.parse("support@someshop.zendesk.com").shared());
        assertTrue(Sender.parse("scheduling@acuityscheduling.com").shared());
        assertTrue(Sender.parse("noreply@mews.li").shared());
        assertTrue(Sender.parse("noreply@zynyo.com").shared());
        assertFalse(Sender.parse("noreply@uber.com").shared());
    }

    @Test
    void noAddressIsUnknown() {
        assertFalse(Sender.parse("Undisclosed recipients").isKnown());
    }

    @Test
    void aPersonalMailboxIsToldApartFromAServiceSharedByBusinesses() {
        assertTrue(Sender.parse("Jan <jan.jansen@gmail.com>").personal());
        assertTrue(Sender.parse("someone@ziggo.nl").personal());
        assertFalse(Sender.parse("receipts@stripe.com").personal());
        assertFalse(Sender.parse("noreply@uber.com").personal());
    }

    @Test
    void aBookingPageServiceIsSharedByTheBusinessesUsingIt() {
        assertTrue(Sender.parse("Example Law <noreply@bookeo.com>").shared());
    }
}
