package work.osmosis.mailsorter.sort;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import org.junit.jupiter.api.Test;

class BrandColourTest {

    private static BufferedImage icon(Color background, Color mark, int markSize) {
        BufferedImage image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        if (background != null) {
            g.setColor(background);
            g.fillRect(0, 0, 64, 64);
        }
        g.setColor(mark);
        g.fillRect(32 - markSize / 2, 32 - markSize / 2, markSize, markSize);
        g.dispose();
        return image;
    }

    @Test
    void aColouredMarkOnWhiteIsTheMarksColourNotTheWhite() {
        // A green mark on a mostly white tile.
        int main = BrandColour.main(icon(Color.WHITE, new Color(0x5d9948), 24));
        var colour = BrandColour.nearest(main);

        assertTrue(colour.background().matches("#(16a766|149e60|2a9c68|44b984|3dc789|0b804b|1a764d)"), colour.toString());
    }

    @Test
    void aBlackMarkOnWhiteIsBlack() {
        // A black letter on white.
        assertEquals(new BrandColour.Colour("#000000", "#ffffff"),
                BrandColour.nearest(BrandColour.main(icon(Color.WHITE, Color.BLACK, 24))));
    }

    @Test
    void aSolidColourIconOnTransparencyIsThatColour() {
        // A red disc with nothing around it.
        var colour = BrandColour.nearest(BrandColour.main(icon(null, new Color(0xda3743), 60)));

        assertTrue(colour.background().matches("#(cc3a21|e66550|fb4c2f|ac2b16)"), colour.toString());
        assertEquals("#ffffff", colour.text());
    }

    @Test
    void lightLabelsGetDarkText() {
        assertEquals("#000000", BrandColour.nearest(0xfff5d0).text());
    }

    @Test
    void everyColourOffered() {
        for (String hex : BrandColour.PALETTE) {
            assertEquals(hex, BrandColour.nearest(Integer.parseInt(hex.substring(1), 16)).background());
        }
    }
}
