package work.osmosis.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Nothing flashes as it moves. For as long as a transform or a fade runs, the browser gives the part a drawing of its own, and
 * whatever lies over it another; on a tablet a drawing made anew is missing for a frame or two. So parts move by the numbers
 * registered in the style sheet, which only paint, and the page itself keeps its drawing for good.
 */
class PageLayersTest {

    /** Endless ones, which would have the page paint for hours or only fade, and the pictures an iPhone moves as it changes screens. */
    private static final Set<String> LIFTED = Set.of("drift", "ghost", "spin", "pulse", "tx-hold", "tx-out", "tx-in");

    /** The sheet and its shade slide whole: each has a will-change from the moment it is there. */
    private static final Set<String> OWN = Set.of(".scrim", ".sheet");

    private static final String MOVES = "(?:transform|opacity|filter|scale|translate|rotate)";
    private static final Pattern RULE = Pattern.compile("([^{};]+)\\{([^{}]*)\\}");
    private static final Pattern EASED = Pattern.compile("(?:^|[\\s;])transition\\s*:(?:[^;]*[\\s,])?(?:all|" + MOVES + ")\\s");
    private static final Pattern FRAMES = Pattern.compile("@keyframes\\s+([-\\w]+)\\s*\\{((?:[^{}]*\\{[^{}]*\\})*)");
    private static final Pattern SCRIPT = Pattern.compile("\\.animate\\([^;]*[{,]\\s*" + MOVES + "\\s*:");

    private final String css = read("app.css");

    @Test
    void nothingIsLiftedOutOfThePageToMove() {
        Set<String> wrong = new TreeSet<>();
        for (Matcher m = RULE.matcher(css); m.find();) {
            if (!OWN.contains(m.group(1).trim()) && EASED.matcher(m.group(2)).find()) {
                wrong.add(m.group(1).trim());
            }
        }
        for (Matcher m = FRAMES.matcher(css); m.find();) {
            if (!LIFTED.contains(m.group(1)) && Pattern.compile("[\\s{;]" + MOVES + "\\s*:").matcher(m.group(2)).find()) {
                wrong.add("@keyframes " + m.group(1));
            }
        }
        for (Matcher m = SCRIPT.matcher(read("index.html")); m.find();) {
            wrong.add(m.group());
        }
        assertEquals(Set.of(), wrong, "move these by --show, --scale, --turn or --slide-x, in a script with paintMove");
    }

    @Test
    void theNumbersAreRegisteredElseTheyWouldJump() {
        for (String number : List.of("--scale", "--show", "--turn", "--slide-x", "--slide-y", "--cut-y")) {
            assertTrue(Pattern.compile("@property " + number + " \\{ syntax: '[^']+'; inherits: false; initial-value: [^;]+; \\}")
                    .matcher(css).find(), number);
        }
    }

    @Test
    void thePageKeepsItsDrawingAsItStartsToScroll() {
        assertTrue(css.contains("#page { will-change: opacity; }") && css.contains("#screen { will-change: transform; }"));
        assertTrue(css.contains("opacity: 0; will-change: opacity; transition") && css.contains(".sheet { will-change: transform; }"));
        assertTrue(read("index.html").contains("<main id=\"page\"><div id=\"screen\">"));
    }

    @Test
    void onlyAnIPhoneTakesPicturesOfTheScreen() {
        assertTrue(css.contains("opacity: 0; will-change: opacity; transition") && css.contains(".sheet { will-change: transform; }"));
        assertTrue(read("index.html").contains("if (!SMOOTH || !document.startViewTransition) {"));
    }

    /** Without it the room under an opened row was left out of its measured height, and the rows below jumped 12px at the end. */
    @Test
    void aRowsHeightHoldsTheRoomUnderWhatItOpensTo() {
        assertTrue(css.contains(".lrow { --c: var(--soft); position: relative; display: flow-root; }"));
    }

    /** Cut off by a move of another kind, it left its own styles on the part for good. */
    @Test
    void aMoveCutOffByAnotherTakesItsStylesAway() {
        String script = read("index.html");
        assertTrue(script.contains("if (x._paint) { x._paint.over(); }") && script.contains("a.over = function () { clear(); a.cancel(); };"));
    }

    private static String read(String file) {
        try (var in = PageLayersTest.class.getResourceAsStream("/static/" + file)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replaceAll("(?s)/\\*.*?\\*/", "");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
