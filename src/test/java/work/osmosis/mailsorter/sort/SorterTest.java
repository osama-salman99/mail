package work.osmosis.mailsorter.sort;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SorterTest {

    @Test
    void unlabelledMailIsLookedAtHoweverOld() {
        // Emails from before a two-day window must not stay unlabelled.
        assertFalse(Sorter.NEW_UNLABELLED.contains("newer_than"), Sorter.NEW_UNLABELLED);
        assertFalse(Sorter.NEW_UNLABELLED.contains("after:"), Sorter.NEW_UNLABELLED);
        assertTrue(Sorter.NEW_UNLABELLED.contains("has:nouserlabels"), Sorter.NEW_UNLABELLED);
    }
}
