package com.unis.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.font.TextAttribute;
import java.awt.geom.Ellipse2D;
import java.awt.geom.GeneralPath;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Draws a winner's share card as a PNG on the server, so the social drafts
 * job (SocialDraftService) has an image file to hand Instagram and TikTok.
 *
 * A Java copy of the browser's card (unis-sample src/utils/awardCard.js, the
 * 1080×1350 "post" shape, blue theme): night sky deepening into the theme
 * colour, equalizer skyline, wordmark, award line, the picture in its foil
 * with the edge and badge (◆ Chrome · № 048), the name, "by" line for songs,
 * the jurisdiction · genre · period line, and "Decided by …". If you change
 * one, change the other.
 *
 * Fonts (Inter, Instrument Serif) and the wordmark live in
 * src/main/resources/cards/, so the server draws the same type as the site.
 *
 * Pictures: a song's cover art or the artist's photo, fetched from the media
 * bucket. Winners under 17 come without a photo (AwardCardService leaves it
 * out) and get their initial on a theme tile, as does anyone whose picture
 * can't be read. WebP and AVIF uploads are decoded through ffmpeg, which the
 * server image already has (Dockerfile).
 */
@Service
public class AwardCardImageService {

    private static final Logger log = LoggerFactory.getLogger(AwardCardImageService.class);

    public static final int W = 1080;
    public static final int H = 1350;

    private static final Color ACCENT = hex("#163387"); // blue theme
    private static final int[] BLACK = {7, 8, 12};
    private static final int[] WHITE = {255, 255, 255};

    private static final String[] RAINBOW = {"#fb6f7e", "#f9c25c", "#5ef08a", "#5fd2fb", "#b27cf6"};
    private static final Map<String, String[]> FOIL_EDGE = Map.of(
            "chrome", new String[]{"#f4f7fb", "#9aa6b8", "#ffffff", "#7d889b", "#e8edf5"},
            "gold", new String[]{"#fff1c2", "#d6a23a", "#fff6d6", "#a8741c", "#f3d27a"},
            "prism", RAINBOW,
            "cosmos", new String[]{"#fb6f7e", "#f9c25c", "#5ef08a", "#5fd2fb", "#b27cf6", "#9fe7ff"});
    private static final Map<String, String[]> FOIL_INFO = Map.of( // name, ink
            "chrome", new String[]{"Chrome", "#d9e1ee"},
            "prism", new String[]{"Prism", "#c7b8ff"},
            "gold", new String[]{"Gold", "#f3d27a"},
            "cosmos", new String[]{"Cosmos", "#9fe7ff"});

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    @Value("${app.frontend.url:https://unismusic.com}")
    private String frontendUrl;

    @Value("${cloudflare.r2.public-url:https://cdn.unismusic.com}")
    private String mediaPublicUrl;

    @Value("${unis.api-base-url:http://localhost:8080}")
    private String apiBaseUrl;

    private Font serif, sans400, sans600, sans700, sans800;
    private BufferedImage wordmark;

    // ── Fonts and wordmark, loaded once ─────────────────────────────────────
    private synchronized void loadAssets() {
        if (serif != null) return;
        serif = font("InstrumentSerif-Regular.ttf", "Serif");
        sans400 = font("Inter-Regular.ttf", "SansSerif");
        sans600 = font("Inter-SemiBold.ttf", "SansSerif");
        sans700 = font("Inter-Bold.ttf", "SansSerif");
        sans800 = font("Inter-ExtraBold.ttf", "SansSerif");
        try (InputStream in = getClass().getResourceAsStream("/cards/wordmark-blue.png")) {
            wordmark = in == null ? null : ImageIO.read(in);
        } catch (Exception e) {
            log.warn("[AwardCardImage] action=load_wordmark status=fail err={}", e.getMessage());
        }
    }

    private Font font(String file, String fallback) {
        try (InputStream in = getClass().getResourceAsStream("/cards/" + file)) {
            if (in != null) return Font.createFont(Font.TRUETYPE_FONT, in);
        } catch (Exception e) {
            log.warn("[AwardCardImage] action=load_font file={} status=fail err={}", file, e.getMessage());
        }
        return new Font(fallback, Font.PLAIN, 12);
    }

    /** The PNG bytes of the card for one award (a row from AwardCardService). */
    public byte[] renderPng(Map<String, Object> card) throws Exception {
        BufferedImage img = render(card);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    public BufferedImage render(Map<String, Object> card) {
        loadAssets();
        boolean isSong = "song".equals(card.get("targetType"));
        String tier = tierForInterval(str(card.get("interval")));
        BufferedImage picture = fetchPicture(str(isSong ? card.get("artworkUrl") : card.get("photoUrl")));

        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        hints(g);

        // Night sky that deepens into the theme colour, with a glow behind the picture.
        int[] accent = {ACCENT.getRed(), ACCENT.getGreen(), ACCENT.getBlue()};
        g.setPaint(new LinearGradientPaint(0, 0, 0, H, new float[]{0f, 1f},
                new Color[]{rgb(BLACK, 1), rgb(toward(BLACK, accent, 0.5), 1)}));
        g.fillRect(0, 0, W, H);
        float gy = H * 0.36f;
        g.setPaint(new RadialGradientPaint(W / 2f, gy, W * 0.75f, new float[]{30f / (W * 0.75f), 1f},
                new Color[]{rgb(toward(accent, WHITE, 0.2), 0.55), rgb(accent, 0)}));
        g.fillRect(0, 0, W, H);

        // Equalizer bars along the foot, the Unis skyline.
        g.setPaint(rgb(toward(accent, WHITE, 0.15), 0.26));
        int bars = 36;
        double barW = (double) W / bars;
        for (int i = 0; i < bars; i++) {
            double h = 40 + ((Math.sin(i * 1.7) + 1) / 2) * 120 + ((i * 37) % 50);
            g.fill(new Rectangle2DD(i * barW + 3, H - h, barW - 6, h).shape());
        }

        int top = 84;
        int bottom = H - 70;
        int pad = 96;
        int inner = W - pad * 2;

        // Wordmark, top centre.
        int markW = 250;
        double markH = wordmark != null ? markW * (double) wordmark.getHeight() / wordmark.getWidth() : 56;
        if (wordmark != null) {
            g.drawImage(wordmark, (W - markW) / 2, top, markW, (int) Math.round(markH), null);
        } else {
            g.setColor(Color.WHITE);
            g.setFont(sans800.deriveFont(52f));
            center(g, "UNIS", W / 2.0, top + 52);
        }

        // Where to hear it, bottom centre.
        g.setColor(Color.WHITE);
        g.setFont(sans700.deriveFont(34f));
        center(g, host(), W / 2.0, bottom);

        // ── The middle block, measured first so it can be centred ──
        String kind = isSong ? "Song" : "Artist";
        String unit = card.get("unit") == null ? "Day" : str(card.get("unit"));
        String award = (kind + " of the " + unit).toUpperCase(Locale.US);
        String name = isSong ? "“" + nz(card.get("songTitle")) + "”" : nz(card.get("username"));
        String meta = String.join(" · ", nonBlank(card.get("jurisdiction"), card.get("genre"), card.get("periodLabel")));
        String jur = card.get("jurisdiction") == null ? "the neighborhood" : str(card.get("jurisdiction"));
        String decided = "Decided by " + jur + "’s votes, plays and likes";

        int pic = 400;
        int size = 96;
        List<String> nameLines = List.of();
        for (; size >= 54; size -= 4) {
            g.setFont(serif.deriveFont((float) size));
            nameLines = wrap(g, name, inner, 99);
            if (nameLines.size() <= 2) break;
        }
        size = Math.max(size, 54);
        g.setFont(serif.deriveFont((float) size));
        nameLines = wrap(g, name, inner, 2);
        double lineH = size * 1.02;
        final int nameSize = size;
        final List<String> lines = nameLines;

        List<Block> blocks = new ArrayList<>();
        blocks.add(new Block(34, y -> {
            g.setColor(rgb(toward(accent, WHITE, 0.62), 1));
            Map<TextAttribute, Object> attrs = new HashMap<>();
            attrs.put(TextAttribute.TRACKING, 6f / 30f);
            g.setFont(sans800.deriveFont(30f).deriveFont(attrs));
            center(g, award, W / 2.0, y + 30);
        }));
        blocks.add(new Block(pic + 30, y -> drawPicture(g, img, card, isSong, tier, picture, accent, pic, y)));
        blocks.add(new Block(lines.size() * lineH, y -> {
            g.setColor(Color.WHITE);
            g.setFont(serif.deriveFont((float) nameSize));
            for (int i = 0; i < lines.size(); i++) center(g, lines.get(i), W / 2.0, y + nameSize * 0.82 + i * lineH);
        }));
        if (isSong) {
            blocks.add(new Block(48, y -> {
                g.setColor(new Color(255, 255, 255, Math.round(0.88f * 255)));
                g.setFont(sans600.deriveFont(40f));
                center(g, wrap(g, "by " + nz(card.get("username")), inner, 1).get(0), W / 2.0, y + 40);
            }));
        }
        blocks.add(new Block(76, y -> {
            g.setColor(new Color(255, 255, 255, Math.round(0.74f * 255)));
            g.setFont(sans600.deriveFont(30f));
            List<String> m = wrap(g, meta, inner, 1);
            center(g, m.isEmpty() ? "" : m.get(0), W / 2.0, y + 30);
            g.setColor(new Color(255, 255, 255, Math.round(0.56f * 255)));
            g.setFont(sans400.deriveFont(26f));
            center(g, wrap(g, decided, inner, 1).get(0), W / 2.0, y + 68);
        }));

        // Fit: shrink the gaps (never the picture) if the block runs long.
        double areaTop = top + markH + 40;
        double areaBottom = bottom - 60;
        double total = blocks.stream().mapToDouble(b -> b.h).sum();
        double room = areaBottom - areaTop;
        double gap = Math.max(12, Math.min(30, (room - total) / (blocks.size() - 1)));
        double y = areaTop + Math.max(0, (room - total - gap * (blocks.size() - 1)) / 2);
        for (Block b : blocks) {
            b.draw.accept(y);
            y += b.h + gap;
        }
        g.dispose();
        return img;
    }

    // ── The picture, its foil, edge and badge ───────────────────────────────
    private void drawPicture(Graphics2D g, BufferedImage canvas, Map<String, Object> card, boolean isSong,
                             String tier, BufferedImage picture, int[] accent, int pic, double y) {
        double x = (W - pic) / 2.0;
        Shape shape = isSong
                ? new RoundRectangle2D.Double(x, y, pic, pic, 68, 68)
                : new Ellipse2D.Double(W / 2.0 - (pic / 2.0 - 4), y + 4, pic - 8, pic - 8);

        // Soft shadow under the picture (blur 50, 20 down, 50% black).
        Shape shadowShape = isSong ? shape
                : picture != null ? new Ellipse2D.Double(W / 2.0 - (pic / 2.0 + 10), y - 10, pic + 20, pic + 20)
                : new Ellipse2D.Double(x, y, pic, pic);
        drawShadow(g, shadowShape, 0, 20, 25, 0.5f);

        if (picture != null) {
            if (!isSong) {
                g.setColor(rgb(accent, 1));
                g.fill(new Ellipse2D.Double(W / 2.0 - (pic / 2.0 + 10), y - 10, pic + 20, pic + 20));
            }
            Shape old = g.getClip();
            g.clip(shape);
            drawCover(g, picture, x, y, pic, pic);
            g.setClip(old);
        } else {
            Shape tile = isSong ? shape : new Ellipse2D.Double(x, y, pic, pic);
            g.setColor(rgb(accent, 1));
            g.fill(tile);
            String source = isSong ? nz(card.get("songTitle")) : nz(card.get("username"));
            String letter = source.trim().isEmpty() ? "?" : source.trim().substring(0, 1).toUpperCase(Locale.US);
            g.setColor(Color.WHITE);
            g.setFont(serif.deriveFont((float) Math.round(pic * 0.56)));
            center(g, letter, W / 2.0, y + pic / 2.0 + pic * 0.19);
        }

        drawShine(g, canvas, tier, shape, x, y, pic);
        drawEdge(g, tier, shape, x, y, pic);
        Object edition = card.get("edition");
        drawBadge(g, tier, edition == null ? 0 : ((Number) edition).longValue(), W / 2.0, y + pic);
    }

    /** Shine over the picture, blended like the browser's overlay / color-dodge. */
    private void drawShine(Graphics2D g, BufferedImage canvas, String tier, Shape shape, double x, double y, int size) {
        Rectangle box = shape.getBounds();
        BufferedImage layer = new BufferedImage(box.width, box.height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D lg = layer.createGraphics();
        hints(lg);
        lg.translate(-box.x, -box.y);
        String mode;
        float alpha;
        if ("chrome".equals(tier) || "gold".equals(tier)) {
            mode = "overlay";
            alpha = "gold".equals(tier) ? 0.95f : 0.9f;
            lg.setPaint("gold".equals(tier)
                    ? sweep(x, y, size, size * 1.6, new float[]{0f, .26f, .42f, .5f, .56f, .72f, 1f},
                        new Color[]{clear("#fff1c2"), clear("#fff1c2"), hex("#fff1c2"), hex("#d6a23a"), hex("#fff6d6"), clear("#fff6d6"), clear("#fff6d6")})
                    : sweep(x, y, size, size * 1.6, new float[]{0f, .32f, .46f, .52f, .66f, 1f},
                        new Color[]{clear("#ffffff"), clear("#ffffff"), new Color(255, 255, 255, 204), new Color(190, 205, 230, 140), clear("#becde6"), clear("#becde6")}));
            lg.fill(new Rectangle((int) x, (int) y, size, size));
        } else {
            mode = "dodge";
            alpha = "cosmos".equals(tier) ? 0.42f : 0.38f;
            int n = 3 * RAINBOW.length;
            float[] at = new float[n + 1];
            Color[] cs = new Color[n + 1];
            for (int i = 0; i <= n; i++) {
                at[i] = (float) i / n;
                cs[i] = hex(RAINBOW[i % RAINBOW.length]);
            }
            lg.setPaint(sweep(x, y, size, size * 1.5, at, cs));
            lg.fill(new Rectangle((int) x, (int) y, size, size));
        }
        lg.dispose();
        blend(canvas, layer, shape, box, mode, alpha);

        if ("cosmos".equals(tier)) {
            // Stars, the same every time (a fixed scatter, not random).
            Shape old = g.getClip();
            g.clip(shape);
            for (int i = 0; i < 90; i++) {
                double sx = x + ((i * 97.3) % 100) / 100 * size;
                double sy = y + ((i * 61.7 + (i % 7) * 13) % 100) / 100 * size;
                double r = 1.4 + (i % 5) * 0.55;
                g.setColor(new Color(255, 255, 255, Math.round((0.45f + (i % 4) * 0.14f) * 255)));
                g.fill(new Ellipse2D.Double(sx - r, sy - r, r * 2, r * 2));
            }
            g.setClip(old);
        }

        // Soft glare opposite the light.
        BufferedImage glare = new BufferedImage(box.width, box.height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D gg = glare.createGraphics();
        hints(gg);
        gg.translate(-box.x, -box.y);
        float gx = (float) (x + size * 0.7);
        float gyy = (float) (y + size * 0.65);
        gg.setPaint(new RadialGradientPaint(gx, gyy, size * 0.9f, new float[]{0f, 0.2f, 0.46f, 1f},
                new Color[]{new Color(255, 255, 255, 140), new Color(255, 255, 255, 31), clear("#ffffff"), clear("#ffffff")}));
        gg.fill(new Rectangle((int) x, (int) y, size, size));
        gg.dispose();
        blend(canvas, glare, shape, box, "overlay", 0.7f);
    }

    /** The foil edge around the picture's shape. */
    private void drawEdge(Graphics2D g, String tier, Shape shape, double x, double y, int size) {
        String[] colors = FOIL_EDGE.getOrDefault(tier, FOIL_EDGE.get("chrome"));
        float[] at = new float[colors.length];
        Color[] cs = new Color[colors.length];
        for (int i = 0; i < colors.length; i++) {
            at[i] = (float) i / (colors.length - 1);
            cs[i] = hex(colors[i]);
        }
        Stroke old = g.getStroke();
        g.setStroke(new BasicStroke(7f));
        g.setPaint(sweep(x, y, size, size * 1.4, at, cs));
        g.draw(shape);
        g.setStroke(old);
    }

    /** The badge under the picture: ◆ Prism · № 048 */
    private void drawBadge(Graphics2D g, String tier, long edition, double cx, double cy) {
        String[] info = FOIL_INFO.getOrDefault(tier, FOIL_INFO.get("chrome"));
        String text = edition > 0 ? info[0] + "  ·  № " + String.format(Locale.US, "%03d", edition) : info[0];
        g.setFont(sans700.deriveFont(30f));
        double gem = 22, padX = 26;
        double w = g.getFontMetrics().stringWidth(text) + gem + 12 + padX * 2;
        double h = 58;
        Shape pill = new RoundRectangle2D.Double(cx - w / 2, cy - h / 2, w, h, h, h);
        g.setColor(new Color(7, 9, 15, Math.round(0.86f * 255)));
        g.fill(pill);
        g.setStroke(new BasicStroke(2f));
        g.setColor(new Color(255, 255, 255, Math.round(0.22f * 255)));
        g.draw(pill);

        double gx = cx - w / 2 + padX;
        Color ink = hex(info[1]);
        GeneralPath p = new GeneralPath();
        p.moveTo(gx + gem * 0.25, cy - gem * 0.4);
        p.lineTo(gx + gem * 0.75, cy - gem * 0.4);
        p.lineTo(gx + gem, cy - gem * 0.1);
        p.lineTo(gx + gem / 2, cy + gem * 0.48);
        p.lineTo(gx, cy - gem * 0.1);
        p.closePath();
        p.moveTo(gx, cy - gem * 0.1);
        p.lineTo(gx + gem, cy - gem * 0.1);
        g.setStroke(new BasicStroke(2.6f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND));
        g.setColor(ink);
        g.draw(p);
        FontMetrics fm = g.getFontMetrics();
        // textBaseline 'middle' in the browser: centre the cap height on cy.
        float base = (float) (cy + 1 + (fm.getAscent() - fm.getDescent()) / 2.0);
        g.drawString(text, (float) (gx + gem + 12), base);
    }

    // ── Pixel blending, for the browser's overlay and color-dodge ───────────
    private static void blend(BufferedImage canvas, BufferedImage layer, Shape shape, Rectangle box, String mode, float alpha) {
        // The shape as an anti-aliased mask, so the blend stops cleanly at its edge.
        BufferedImage mask = new BufferedImage(box.width, box.height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D mg = mask.createGraphics();
        mg.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        mg.translate(-box.x, -box.y);
        mg.setColor(Color.WHITE);
        mg.fill(shape);
        mg.dispose();
        for (int j = 0; j < box.height; j++) {
            int cy = box.y + j;
            if (cy < 0 || cy >= canvas.getHeight()) continue;
            for (int i = 0; i < box.width; i++) {
                int cx = box.x + i;
                if (cx < 0 || cx >= canvas.getWidth()) continue;
                float m = ((mask.getRGB(i, j) >>> 24) & 255) / 255f;
                if (m <= 0) continue;
                int l = layer.getRGB(i, j);
                float la = ((l >>> 24) & 255) / 255f * alpha * m;
                if (la <= 0) continue;
                int b = canvas.getRGB(cx, cy);
                int out = 0xff000000;
                for (int shift = 16; shift >= 0; shift -= 8) {
                    float cb = ((b >> shift) & 255) / 255f;
                    float cs = ((l >> shift) & 255) / 255f;
                    float r = "dodge".equals(mode)
                            ? (cb == 0 ? 0 : cs >= 1 ? 1 : Math.min(1, cb / (1 - cs)))
                            : (cb <= 0.5f ? 2 * cb * cs : 1 - 2 * (1 - cb) * (1 - cs));
                    float c = cb + (r - cb) * la;
                    out |= (Math.round(Math.max(0, Math.min(1, c)) * 255) & 255) << shift;
                }
                canvas.setRGB(cx, cy, out);
            }
        }
    }

    /** A soft drop shadow: the shape in black, blurred, offset. */
    private static void drawShadow(Graphics2D g, Shape shape, int dx, int dy, int radius, float opacity) {
        Rectangle b = shape.getBounds();
        int padding = radius * 3;
        int w = b.width + padding * 2, h = b.height + padding * 2;
        BufferedImage s = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D sg = s.createGraphics();
        sg.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        sg.translate(padding - b.x, padding - b.y);
        sg.setColor(new Color(0, 0, 0, Math.round(opacity * 255)));
        sg.fill(shape);
        sg.dispose();
        int[] a = new int[w * h];
        for (int j = 0; j < h; j++) for (int i = 0; i < w; i++) a[j * w + i] = (s.getRGB(i, j) >>> 24) & 255;
        int r = Math.max(1, radius / 3);
        for (int pass = 0; pass < 3; pass++) { // three box blurs ≈ a Gaussian
            a = boxBlur(a, w, h, r, true);
            a = boxBlur(a, w, h, r, false);
        }
        for (int j = 0; j < h; j++) for (int i = 0; i < w; i++) s.setRGB(i, j, a[j * w + i] << 24);
        g.drawImage(s, b.x - padding + dx, b.y - padding + dy, null);
    }

    private static int[] boxBlur(int[] src, int w, int h, int r, boolean horizontal) {
        int[] dst = new int[src.length];
        int span = r * 2 + 1;
        if (horizontal) {
            for (int j = 0; j < h; j++) {
                int sum = 0;
                for (int i = -r; i <= r; i++) sum += src[j * w + clamp(i, w)];
                for (int i = 0; i < w; i++) {
                    dst[j * w + i] = sum / span;
                    sum += src[j * w + clamp(i + r + 1, w)] - src[j * w + clamp(i - r, w)];
                }
            }
        } else {
            for (int i = 0; i < w; i++) {
                int sum = 0;
                for (int j = -r; j <= r; j++) sum += src[clamp(j, h) * w + i];
                for (int j = 0; j < h; j++) {
                    dst[j * w + i] = sum / span;
                    sum += src[clamp(j + r + 1, h) * w + i] - src[clamp(j - r, h) * w + i];
                }
            }
        }
        return dst;
    }

    private static int clamp(int v, int n) {
        return v < 0 ? 0 : v >= n ? n - 1 : v;
    }

    /** A gradient across the picture at the CSS card's 115°, its band at (0.32, 0.3). */
    private static LinearGradientPaint sweep(double x, double y, int size, double length, float[] at, Color[] colors) {
        double[] dir = {Math.sin(Math.toRadians(115)), -Math.cos(Math.toRadians(115))};
        double cx = x + size * 0.32;
        double cy = y + size * 0.3;
        double x0 = cx - dir[0] * length * 0.49;
        double y0 = cy - dir[1] * length * 0.49;
        return new LinearGradientPaint((float) x0, (float) y0,
                (float) (x0 + dir[0] * length), (float) (y0 + dir[1] * length), at, colors);
    }

    // ── Pictures from the media bucket ──────────────────────────────────────
    private BufferedImage fetchPicture(String url) {
        String full = mediaUrl(url);
        if (full == null) return null;
        try {
            HttpResponse<byte[]> res = http.send(HttpRequest.newBuilder(URI.create(full))
                    .timeout(Duration.ofSeconds(15)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            if (res.statusCode() != 200 || res.body().length == 0) {
                log.warn("[AwardCardImage] action=fetch_picture status=fail http={} url={}", res.statusCode(), full);
                return null;
            }
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(res.body()));
            return img != null ? img : decodeWithFfmpeg(res.body());
        } catch (Exception e) {
            log.warn("[AwardCardImage] action=fetch_picture status=fail url={} err={}", full, e.getMessage());
            return null;
        }
    }

    /** WebP, AVIF and other formats Java can't read: ffmpeg turns them into a PNG. */
    private BufferedImage decodeWithFfmpeg(byte[] bytes) {
        Path in = null, out = null;
        try {
            in = Files.createTempFile("card-in-", ".img");
            out = Files.createTempFile("card-out-", ".png");
            Files.write(in, bytes);
            Process p = new ProcessBuilder("ffmpeg", "-y", "-loglevel", "error", "-i", in.toString(),
                    "-frames:v", "1", out.toString()).redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            if (!p.waitFor(20, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            return p.exitValue() == 0 ? ImageIO.read(out.toFile()) : null;
        } catch (Exception e) {
            log.warn("[AwardCardImage] action=ffmpeg_decode status=fail err={}", e.getMessage());
            return null;
        } finally {
            try { if (in != null) Files.deleteIfExists(in); } catch (Exception ignored) { }
            try { if (out != null) Files.deleteIfExists(out); } catch (Exception ignored) { }
        }
    }

    /**
     * Same rules as the site's buildUrl: private R2 addresses become the public
     * media address, full URLs pass through, relative paths hang off the API.
     * Only the media bucket and the API are fetched, nothing else.
     */
    String mediaUrl(String url) {
        if (url == null || url.isBlank()) return null;
        String u = url.trim();
        String media = trimSlash(mediaPublicUrl);
        if (u.contains("r2.cloudflarestorage.com")) {
            int i = u.indexOf("/unis-media/uploads/");
            if (i >= 0) u = media + u.substring(i + "/unis-media".length());
            else if ((i = u.indexOf("/uploads/")) >= 0) u = media + u.substring(i);
            else u = media + URI.create(u.replace(" ", "%20")).getPath();
        } else if (!u.startsWith("http")) {
            String api = trimSlash(apiBaseUrl).replaceAll("/api$", "");
            u = api + (u.startsWith("/") ? "" : "/") + u;
        }
        u = u.replace(" ", "%20");
        String api = trimSlash(apiBaseUrl).replaceAll("/api$", "");
        return (u.startsWith(media + "/") || u.startsWith(api + "/")) ? u : null;
    }

    // ── Helpers ─────────────────────────────────────────────────────────────
    private record Block(double h, java.util.function.DoubleConsumer draw) { }

    private record Rectangle2DD(double x, double y, double w, double h) {
        Shape shape() { return new java.awt.geom.Rectangle2D.Double(x, y, w, h); }
    }

    private static void hints(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
    }

    private static void drawCover(Graphics2D g, BufferedImage img, double x, double y, double w, double h) {
        double s = Math.max(w / img.getWidth(), h / img.getHeight());
        double sw = w / s, sh = h / s;
        int sx = (int) Math.round((img.getWidth() - sw) / 2), sy = (int) Math.round((img.getHeight() - sh) / 2);
        g.drawImage(img, (int) Math.round(x), (int) Math.round(y), (int) Math.round(x + w), (int) Math.round(y + h),
                sx, sy, (int) Math.round(sx + sw), (int) Math.round(sy + sh), null);
    }

    private static void center(Graphics2D g, String text, double cx, double baseline) {
        if (text == null || text.isEmpty()) return;
        double w = g.getFont().getStringBounds(text, g.getFontRenderContext()).getWidth();
        g.drawString(text, (float) (cx - w / 2), (float) baseline);
    }

    /** Splits text into lines that fit maxWidth at the current font, at most maxLines (the last ellipsized). */
    private static List<String> wrap(Graphics2D g, String text, double maxWidth, int maxLines) {
        String[] words = nz(text).trim().split("\\s+");
        List<String> lines = new ArrayList<>();
        String line = "";
        for (String word : words) {
            if (word.isEmpty()) continue;
            String next = line.isEmpty() ? word : line + " " + word;
            if (width(g, next) <= maxWidth || line.isEmpty()) line = next;
            else { lines.add(line); line = word; }
        }
        if (!line.isEmpty()) lines.add(line);
        if (lines.isEmpty()) lines.add("");
        if (lines.size() <= maxLines) return lines;
        List<String> kept = new ArrayList<>(lines.subList(0, maxLines));
        String last = kept.get(maxLines - 1);
        while (last.length() > 1 && width(g, last + "…") > maxWidth) last = last.substring(0, last.length() - 1);
        kept.set(maxLines - 1, last + "…");
        return kept;
    }

    private static double width(Graphics2D g, String s) {
        return g.getFont().getStringBounds(s, g.getFontRenderContext()).getWidth();
    }

    static String tierForInterval(String interval) {
        return switch (interval == null ? "" : interval.toLowerCase(Locale.US)) {
            case "weekly" -> "prism";
            case "monthly", "quarterly", "midterm" -> "gold";
            case "annual" -> "cosmos";
            default -> "chrome";
        };
    }

    private String host() {
        try {
            String h = URI.create(frontendUrl).getHost();
            return h == null ? "unismusic.com" : h.replaceFirst("^www\\.", "");
        } catch (Exception e) {
            return "unismusic.com";
        }
    }

    private static List<String> nonBlank(Object... vals) {
        List<String> out = new ArrayList<>();
        for (Object v : vals) if (v != null && !String.valueOf(v).isBlank()) out.add(String.valueOf(v));
        return out;
    }

    private static int[] toward(int[] rgb, int[] target, double k) {
        return new int[]{(int) Math.round(rgb[0] + (target[0] - rgb[0]) * k),
                (int) Math.round(rgb[1] + (target[1] - rgb[1]) * k),
                (int) Math.round(rgb[2] + (target[2] - rgb[2]) * k)};
    }

    private static Color rgb(int[] c, double a) {
        return new Color(c[0], c[1], c[2], (int) Math.round(a * 255));
    }

    private static Color hex(String h) {
        int n = Integer.parseInt(h.substring(1), 16);
        return new Color(n >> 16, (n >> 8) & 255, n & 255);
    }

    /** A colour at zero opacity: gradients fade toward it without going grey, as canvas does. */
    private static Color clear(String h) {
        Color c = hex(h);
        return new Color(c.getRed(), c.getGreen(), c.getBlue(), 0);
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static String nz(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static String trimSlash(String s) {
        return s == null ? "" : s.replaceAll("/+$", "");
    }
}
