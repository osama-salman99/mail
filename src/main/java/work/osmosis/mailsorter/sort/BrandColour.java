package work.osmosis.mailsorter.sort;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The company's own colour for a label made after it, the way people colour theirs by hand (Uber
 * and GitHub black, a green bank's label green): the main colour of the site's icon, moved to the
 * nearest colour Gmail allows on a label.
 */
@Component
public class BrandColour {

    private static final Logger log = LoggerFactory.getLogger(BrandColour.class);

    /** A label colour: the background, and black or white text that reads on it. */
    public record Colour(String background, String text) { }

    /** Every colour Gmail accepts on a label; anything else is refused. */
    static final List<String> PALETTE = List.of(
            "#000000", "#434343", "#666666", "#999999", "#cccccc", "#efefef", "#f3f3f3", "#ffffff",
            "#fb4c2f", "#ffad47", "#fad165", "#16a766", "#43d692", "#4a86e8", "#a479e2", "#f691b3",
            "#f6c5be", "#ffe6c7", "#fef1d1", "#b9e4d0", "#c6f3de", "#c9daf8", "#e4d7f5", "#fcdee8",
            "#efa093", "#ffd6a2", "#fce8b3", "#89d3b2", "#a0eac9", "#a4c2f4", "#d0bcf1", "#fbc8d9",
            "#e66550", "#ffbc6b", "#fcda83", "#44b984", "#68dfa9", "#6d9eeb", "#b694e8", "#f7a7c0",
            "#cc3a21", "#eaa041", "#f2c960", "#149e60", "#3dc789", "#3c78d8", "#8e63ce", "#e07798",
            "#ac2b16", "#cf8933", "#d5ae49", "#0b804b", "#2a9c68", "#285bac", "#653e9b", "#b65775",
            "#822111", "#a46a21", "#aa8831", "#076239", "#1a764d", "#1c4587", "#41236d", "#83334c");

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL).build();

    /** The colour for a label named after this site, or null when its icon cannot be had. */
    public Colour of(String site) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://www.google.com/s2/favicons?sz=64&domain="
                    + URLEncoder.encode(site, StandardCharsets.UTF_8))).timeout(Duration.ofSeconds(15)).build();
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            // A site with no icon of its own gets a grey globe with a 404: no colour beats a wrong one.
            if (response.statusCode() != 200) {
                return null;
            }
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(response.body()));
            return image == null ? null : nearest(main(image));
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("No icon colour for {}: {}", site, e.toString());
            return null;
        }
    }

    /**
     * The colour an icon is known by. Its most common <i>colourful</i> colour when it has a fair
     * amount of one (a green logo, not the white around it); otherwise dark when it has dark
     * marks (a black letter on white), else white.
     */
    static int main(BufferedImage image) {
        Map<Integer, int[]> colourful = new HashMap<>();
        long opaque = 0;
        long dark = 0;
        long colourfulCount = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int argb = image.getRGB(x, y);
                if ((argb >>> 24) < 128) {
                    continue;
                }
                opaque++;
                int r = (argb >> 16) & 0xff;
                int g = (argb >> 8) & 0xff;
                int b = argb & 0xff;
                int max = Math.max(r, Math.max(g, b));
                int min = Math.min(r, Math.min(g, b));
                if (max >= 64 && (max - min) >= 0.35 * max) {
                    colourfulCount++;
                    // Shades of one colour fall together; the bucket keeps their sum to average.
                    int[] sum = colourful.computeIfAbsent(((r >> 5) << 6) | ((g >> 5) << 3) | (b >> 5), k -> new int[4]);
                    sum[0] += r;
                    sum[1] += g;
                    sum[2] += b;
                    sum[3]++;
                } else if (max < 90) {
                    dark++;
                }
            }
        }
        if (opaque > 0 && colourfulCount >= opaque * 0.1) {
            int[] top = colourful.values().stream().max((a, b) -> Integer.compare(a[3], b[3])).orElseThrow();
            return ((top[0] / top[3]) << 16) | ((top[1] / top[3]) << 8) | (top[2] / top[3]);
        }
        return opaque > 0 && dark >= opaque * 0.1 ? 0x000000 : 0xffffff;
    }

    /** The allowed label colour that looks closest, with text that reads on it. */
    static Colour nearest(int rgb) {
        double[] want = lab(rgb);
        String best = null;
        double bestDistance = Double.MAX_VALUE;
        for (String hex : PALETTE) {
            double[] have = lab(Integer.parseInt(hex.substring(1), 16));
            double d = Math.pow(want[0] - have[0], 2) + Math.pow(want[1] - have[1], 2) + Math.pow(want[2] - have[2], 2);
            if (d < bestDistance) {
                bestDistance = d;
                best = hex;
            }
        }
        double lightness = lab(Integer.parseInt(best.substring(1), 16))[0];
        return new Colour(best, lightness > 65 ? "#000000" : "#ffffff");
    }

    /** CIE L*a*b*, where distance matches how different two colours look. */
    private static double[] lab(int rgb) {
        double r = linear((rgb >> 16) & 0xff);
        double g = linear((rgb >> 8) & 0xff);
        double b = linear(rgb & 0xff);
        double x = f((0.4124 * r + 0.3576 * g + 0.1805 * b) / 0.95047);
        double y = f(0.2126 * r + 0.7152 * g + 0.0722 * b);
        double z = f((0.0193 * r + 0.1192 * g + 0.9505 * b) / 1.08883);
        return new double[] {116 * y - 16, 500 * (x - y), 200 * (y - z)};
    }

    private static double linear(int c) {
        double v = c / 255.0;
        return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
    }

    private static double f(double t) {
        return t > 216.0 / 24389 ? Math.cbrt(t) : (24389.0 / 27 * t + 16) / 116;
    }
}
