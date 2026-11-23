package work.osmosis.mail;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Every search field narrows its list as you type, so the keyboard's search key has nothing left to do: it must
 * put the keyboard away and leave the results in view, not sit there doing nothing with the keyboard still up.
 */
class SearchKeyHidesKeyboardTest {

    @Test
    void everySearchFieldSaysSearchOnItsKeyAndLetsTheKeyboardGo() throws Exception {
        String page = Files.readString(Path.of("src/main/resources/static/index.html"));
        Matcher field = Pattern.compile("<input type=\"search\"[^>]*>").matcher(page);
        int seen = 0;
        while (field.find()) {
            seen++;
            String tag = field.group();
            Matcher id = Pattern.compile("id=\"([^\"]+)\"").matcher(tag);
            assertTrue(id.find(), "a search field without an id: " + tag);
            assertTrue(tag.contains("enterkeyhint=\"search\""), id.group(1) + "'s key should read Search");
            assertTrue(page.contains("searchKeys(document.getElementById('" + id.group(1) + "'))"),
                    id.group(1) + " should put the keyboard away on its search key");
        }
        assertTrue(seen >= 2, "expected the Labels and Move searches");
        assertTrue(page.contains("if (e.key === 'Enter') { e.preventDefault(); input.blur(); return; }"));
    }
}
