package work.osmosis.mailsorter.sort;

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
    void noAddressIsUnknown() {
        assertFalse(Sender.parse("Undisclosed recipients").isKnown());
    }
}
