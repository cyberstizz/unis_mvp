package com.unis.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.Ellipse2D;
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
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Draws a winner's share card as a PNG on the server, so the social drafts
 * job (SocialDraftService) has an image file to hand Instagram and TikTok.
 *
 * ★ Dec 2026, the record card: a Java copy of the browser's picture
 * (unis-sample src/utils/awardCard.js, the 1080×1350 "post" shape, blue
 * logo). "Harlem picked Lenox Kane." over the award card: the winner's photo
 * as the label of a record, or the record sliding out from behind the song's
 * cover. The finish is the length of the race: silver (Day), rainbow (Week),
 * gold (Month, Quarter, Half-Year), black with stars (Year). The colours come
 * from the picture. If you change one, change the other.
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
    private static final int[] NIGHT = {8, 9, 15};

    /**
     * The four finishes. disc: the colours around the record, starting at
     * `turn` degrees from the top, evenly spaced. edge: the card's rim, corner
     * to corner. ink: the award's name (left to right, or top to bottom for
     * the metals).
     */
    private record Finish(double turn, String[] disc, String[] edge, String[] ink, boolean metal) { }

    private static final Finish SILVER = new Finish(20,
            new String[]{"#f5f8fc", "#8f9aac", "#dfe5ee", "#76818f", "#f2f5fa", "#8a95a7", "#e3e8f0", "#7b8696", "#f5f8fc"},
            new String[]{"#ffffff", "#8d97a8", "#eef2f8", "#6f7a8c", "#f8fafc", "#9aa5b6"},
            new String[]{"#ffffff", "#c3ccd9"}, true);
    private static final Finish RAINBOW = new Finish(10,
            new String[]{"#ff8fa8", "#ffd27d", "#b8f7a0", "#7df0dc", "#7fc4ff", "#b79bff", "#ff9be0", "#ffb48a",
                    "#eaf58c", "#8af7c0", "#86d2ff", "#b0a0ff", "#ff8fa8"},
            new String[]{"#ffd9e6", "#ffe7a8", "#a9f5d0", "#9fdcff", "#cdb4ff", "#ffd0ea"},
            new String[]{"#ffc6d8", "#ffe9b0", "#b9f7d8", "#b1deff", "#dcc8ff"}, false);
    private static final Finish GOLD = new Finish(20,
            new String[]{"#fff0bd", "#c48f2b", "#ffe38f", "#a06f18", "#fff2c6", "#bd8826", "#ffdf86", "#a87820", "#fff0bd"},
            new String[]{"#fff3c9", "#c8922d", "#ffefb8", "#9a6a16", "#ffe79c", "#c08a28"},
            new String[]{"#fff6d8", "#efc557"}, true);
    private static final Finish BLACK_STARS = new Finish(318,
            new String[]{"#ff7aa8", "#8a5af0", "#0b0d1a", "#0b0d1a", "#0b0d1a", "#2b6fd0", "#7ff0e8", "#6a4bd0",
                    "#0b0d1a", "#0b0d1a", "#0b0d1a", "#ffcf7a", "#ff7aa8"},
            new String[]{"#ff9fc0", "#1a1c2c", "#8fe3ff", "#14162a", "#c6a5ff", "#1a1c2c", "#ffe08a"},
            new String[]{"#ffd6e6", "#cfe9ff", "#dccbff", "#ffe9b0"}, false);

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

    private Font serif, italic, sans400, sans600, sans700, sans800;
    private BufferedImage wordmark;

    // ── Fonts and wordmark, loaded once ─────────────────────────────────────
    private synchronized void loadAssets() {
        if (serif != null) return;
        serif = font("InstrumentSerif-Regular.ttf", "Serif");
        italic = font("InstrumentSerif-Italic.ttf", "Serif");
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
        Finish finish = finishFor(str(card.get("interval")));
        BufferedImage picture = fetchPicture(str(isSong ? card.get("artworkUrl") : card.get("photoUrl")));
        int[] accent = {ACCENT.getRed(), ACCENT.getGreen(), ACCENT.getBlue()};
        int[][] tint = tint(picture, accent);

        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        hints(g);

        // The picture's own colours, deepening into the night.
        g.setPaint(new LinearGradientPaint(0, 0, 0, H, new float[]{0f, 0.9f}, new Color[]{rgb(tint[1], 1), rgb(NIGHT, 1)}));
        g.fillRect(0, 0, W, H);
        glow(g, W / 2.0, H * 0.45, W * 0.72, rgb(tint[0], 0.95));

        // "Harlem picked Lenox Kane."
        String place = card.get("jurisdiction") == null ? "The neighborhood" : str(card.get("jurisdiction"));
        String headline = place + " picked " + (isSong ? "this song." : nz(card.get("username")) + ".");
        int size = 104;
        for (; size > 60; size -= 4) {
            g.setFont(italic.deriveFont((float) size));
            if (width(g, headline) <= W - 140) break;
        }
        g.setFont(italic.deriveFont((float) size));
        if (width(g, headline) > W - 140) { // a very long name: it's on the card anyway
            headline = place + " picked this artist.";
            g.setFont(italic.deriveFont(92f));
        }
        g.setColor(Color.WHITE);
        center(g, wrap(g, headline, W - 140, 1).get(0), W / 2.0, 152);

        double cardW = 660;
        drawCard(g, card, isSong, finish, picture, tint, accent, (W - cardW) / 2, 212, cardW);

        g.setColor(Color.WHITE);
        g.setFont(sans700.deriveFont(38f));
        center(g, host(), W / 2.0, H - 78);
        g.dispose();
        return img;
    }

    // ── The card. e = 1% of its width, the unit the site's card is drawn in ──
    private void drawCard(Graphics2D g, Map<String, Object> card, boolean isSong, Finish finish, BufferedImage picture,
                          int[][] tint, int[] accent, double x, double y, double w) {
        double e = w / 100, h = 142 * e, cx = x + w / 2;
        Shape outer = new RoundRectangle2D.Double(x, y, w, h, 14 * e, 14 * e);
        drawShadow(g, outer, 0, (int) (4 * e), (int) (7 * e), 0.6f);
        g.setPaint(spread(x, y, x + w, y + h, finish.edge()));
        g.fill(outer);

        Shape inner = new RoundRectangle2D.Double(x + 1.05 * e, y + 1.05 * e, w - 2.1 * e, h - 2.1 * e, 12 * e, 12 * e);
        Shape oldClip = g.getClip();
        g.setPaint(new LinearGradientPaint((float) x, (float) y, (float) x, (float) (y + h), new float[]{0f, 0.82f},
                new Color[]{rgb(tint[1], 1), rgb(NIGHT, 1)}));
        g.fill(inner);
        g.clip(inner);
        glow(g, cx, y + 54 * e, 66 * e, rgb(tint[0], 1));

        // Grooves pressed into the card, around the record.
        g.setStroke(new BasicStroke((float) (0.8 * e)));
        for (double r = 38; r < 90; r += 2.2) {
            double fade = r < 46 ? 0.075 : 0.075 * Math.max(0, 1 - (r - 46) / 34);
            g.setColor(new Color(255, 255, 255, (int) Math.round(fade * 255)));
            g.draw(circle(cx, y + 55 * e, r * e));
        }
        g.setPaint(new LinearGradientPaint((float) x, (float) (y + 6 * e), (float) x, (float) (y + 22 * e), new float[]{0f, 1f},
                new Color[]{rgb(NIGHT, 1), rgb(NIGHT, 0)}));
        g.fill(new java.awt.geom.Rectangle2D.Double(x, y, w, 22 * e));

        // The logo.
        double markW = 32 * e;
        if (wordmark != null) {
            double markH = markW * wordmark.getHeight() / wordmark.getWidth();
            g.drawImage(wordmark, (int) Math.round(cx - markW / 2), (int) Math.round(y + 8.6 * e - markH / 2),
                    (int) Math.round(markW), (int) Math.round(markH), null);
        } else {
            g.setColor(Color.WHITE);
            g.setFont(sans800.deriveFont((float) (8 * e)));
            center(g, "UNIS", cx, y + 11.5 * e);
        }

        // The record, then the photo as its label or the cover in front of it.
        double discY = y + (isSong ? 51 : 56) * e;
        double discR = (isSong ? 36.5 : 39) * e;
        drawShadow(g, circle(cx, discY, discR), 0, (int) (3 * e), (int) (3.5 * e), 0.55f);
        drawDisc(g, finish, cx, discY, discR);
        String letterSource = isSong ? nz(card.get("songTitle")) : nz(card.get("username"));
        String letter = letterSource.trim().isEmpty() ? "?" : letterSource.trim().substring(0, 1).toUpperCase(Locale.US);
        double side = (isSong ? 62 : 47) * e;
        double px = cx - side / 2;
        double py = isSong ? y + 34 * e : discY - side / 2;
        Shape shape = isSong ? new RoundRectangle2D.Double(px, py, side, side, 5.2 * e, 5.2 * e) : circle(cx, discY, side / 2);
        if (isSong) {
            drawShadow(g, shape, 0, (int) (2 * e), (int) (3 * e), 0.65f);
        } else {
            g.setColor(new Color(255, 255, 255, 102));
            g.fill(circle(cx, discY, side / 2 + 1.9 * e));
            g.setColor(hex("#0a0b12"));
            g.fill(circle(cx, discY, side / 2 + 1.4 * e));
        }
        if (picture != null) {
            Shape was = g.getClip();
            g.clip(shape);
            drawCover(g, picture, px, py, side, side);
            g.setClip(was);
        } else {
            g.setColor(rgb(accent, 1));
            g.fill(shape);
            g.setColor(Color.WHITE);
            g.setFont(serif.deriveFont((float) (side * 0.56)));
            center(g, letter, cx, py + side / 2 + side * 0.19);
        }
        if (isSong) {
            g.setColor(new Color(255, 255, 255, 56));
            g.setStroke(new BasicStroke((float) (0.3 * e)));
            g.draw(shape);
        }

        // A soft sheen across the card.
        g.setPaint(new LinearGradientPaint((float) x, (float) (y + 20 * e), (float) (x + w), (float) (y + 66 * e),
                new float[]{0.3f, 0.46f, 0.6f},
                new Color[]{clear("#ffffff"), new Color(255, 255, 255, 26), clear("#ffffff")}));
        g.fill(new java.awt.geom.Rectangle2D.Double(x, y, w, h));

        // The words.
        double room = w - 10 * e;
        String unit = card.get("unit") == null ? "Day" : str(card.get("unit"));
        String award = (isSong ? "Song" : "Artist") + " of the " + unit;
        double awardSize = 11.6 * e;
        g.setFont(italic.deriveFont((float) awardSize));
        double awardW = width(g, award);
        if (awardW > room) {
            awardSize *= room / awardW;
            g.setFont(italic.deriveFont((float) awardSize));
            awardW = width(g, award);
        }
        double base = y + 113.5 * e;
        g.setPaint(finish.metal()
                ? spread(cx, base - awardSize * 0.75, cx, base + awardSize * 0.2, finish.ink())
                : spread(cx - awardW / 2, base, cx + awardW / 2, base, finish.ink()));
        center(g, award, cx, base);

        g.setColor(Color.WHITE);
        String name = isSong ? nz(card.get("songTitle")) : nz(card.get("username"));
        double nameSize = 7.2;
        g.setFont(sans800.deriveFont((float) (nameSize * e)));
        while (nameSize > 4.8 && width(g, name) > room) {
            nameSize -= 0.3;
            g.setFont(sans800.deriveFont((float) (nameSize * e)));
        }
        center(g, wrap(g, name, room, 1).get(0), cx, y + 123.5 * e);

        g.setColor(new Color(255, 255, 255, 214));
        g.setFont(sans400.deriveFont((float) (4.6 * e)));
        String where = String.join(" ", nonBlank(card.get("jurisdiction"), card.get("genre")));
        String line = String.join(", ", nonBlank(isSong ? card.get("username") : null, where,
                period(str(card.get("interval")), str(card.get("awardDate")))));
        center(g, wrap(g, line, room, 1).get(0), cx, y + 131 * e);
        g.setClip(oldClip);
    }

    /** The record: colour runs around it, grooves run along it, two streaks of light cross it. */
    private static void drawDisc(Graphics2D g, Finish finish, double cx, double cy, double radius) {
        int n = (int) Math.ceil(radius * 2) + 2;
        BufferedImage disc = new BufferedImage(n, n, BufferedImage.TYPE_INT_ARGB);
        int[][] stops = new int[finish.disc().length][];
        for (int i = 0; i < stops.length; i++) {
            Color c = hex(finish.disc()[i]);
            stops[i] = new int[]{c.getRed(), c.getGreen(), c.getBlue()};
        }
        double mid = n / 2.0, groove = radius / 39 * 1.3;
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                double dx = i + 0.5 - mid, dy = j + 0.5 - mid, r = Math.hypot(dx, dy);
                double cover = Math.min(1, Math.max(0, radius - r + 0.5));
                if (cover <= 0) continue;
                double turn = Math.toDegrees(Math.atan2(dx, -dy)); // from the top, clockwise
                double at = (((turn - finish.turn()) % 360 + 360) % 360) / 360 * (stops.length - 1);
                int k = Math.min(stops.length - 2, (int) at);
                double t = at - k;
                double off = ((turn - 300) % 180 + 180) % 180; // two streaks, half a turn apart
                double streak = Math.max(0, 1 - Math.min(off, 180 - off) / 27) * 0.6;
                double ridge = 1 - 0.2 * (1 - Math.abs((r % groove) / groove * 2 - 1));
                double rim = 1 - 0.28 * Math.max(0, (r / radius - 0.85) / 0.15);
                int argb = (int) Math.round(cover * 255) << 24;
                for (int ch = 0; ch < 3; ch++) {
                    double v = stops[k][ch] + (stops[k + 1][ch] - stops[k][ch]) * t;
                    v = 255 - (255 - v * ridge * rim) * (1 - streak);
                    argb |= (int) Math.round(Math.max(0, Math.min(255, v))) << (16 - ch * 8);
                }
                disc.setRGB(i, j, argb);
            }
        }
        if (finish == BLACK_STARS) {
            Graphics2D dg = disc.createGraphics();
            hints(dg);
            dg.setColor(Color.WHITE);
            for (int i = 0; i < 26; i++) { // the same stars every time
                double a = Math.toRadians(i * 137.5), r = radius * (0.64 + ((i * 61) % 30) / 100.0);
                dg.fill(circle(mid + Math.cos(a) * r, mid + Math.sin(a) * r, radius * (0.006 + (i % 4) * 0.0025)));
            }
            dg.dispose();
        }
        g.drawImage(disc, (int) Math.round(cx - mid), (int) Math.round(cy - mid), null);
        g.setStroke(new BasicStroke((float) (radius * 0.013)));
        g.setColor(new Color(255, 255, 255, 90));
        g.draw(circle(cx, cy, radius));
    }

    /** Two colours from the picture: a warm mid tone and a dark one. The theme's when there is none. */
    private static int[][] tint(BufferedImage img, int[] accent) {
        float[] vivid = Color.RGBtoHSB(accent[0], accent[1], accent[2], null);
        if (img != null) {
            double best = -1;
            for (int j = 0; j < 24; j++) {
                for (int i = 0; i < 24; i++) {
                    int p = img.getRGB(i * img.getWidth() / 24, j * img.getHeight() / 24);
                    int r = (p >> 16) & 255, gr = (p >> 8) & 255, b = p & 255;
                    double max = Math.max(r, Math.max(gr, b)) / 255.0, min = Math.min(r, Math.min(gr, b)) / 255.0;
                    double l = (max + min) / 2;
                    double s = max == min ? 0 : (max - min) / (l > 0.5 ? 2 - max - min : max + min);
                    double score = s * (1 - Math.abs(l - 0.5) * 1.6);
                    if (score > best) {
                        best = score;
                        vivid = Color.RGBtoHSB(r, gr, b, null);
                    }
                }
            }
        }
        float s = Math.max(0.25f, Math.min(0.78f, vivid[1]));
        int warm = Color.HSBtoRGB(vivid[0], s, 0.46f), dark = Color.HSBtoRGB(vivid[0], s, 0.22f);
        return new int[][]{{(warm >> 16) & 255, (warm >> 8) & 255, warm & 255}, {(dark >> 16) & 255, (dark >> 8) & 255, dark & 255}};
    }

    /** "Dec 9, 2026", "Dec 7 to 13, 2026", "December 2026", "Oct to Dec 2026", "2026". */
    static String period(String interval, String awardDate) {
        if (awardDate == null || awardDate.isBlank()) return null;
        LocalDate[] p = RaceClockService.periodContaining(interval, LocalDate.parse(awardDate));
        DateTimeFormatter md = DateTimeFormatter.ofPattern("MMM d", Locale.US);
        DateTimeFormatter mon = DateTimeFormatter.ofPattern("MMM", Locale.US);
        int year = p[1].getYear();
        return switch (interval == null ? "" : interval) {
            case "Weekly" -> md.format(p[0]) + " to "
                    + (p[0].getMonth() == p[1].getMonth() ? String.valueOf(p[1].getDayOfMonth()) : md.format(p[1])) + ", " + year;
            case "Monthly" -> DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US).format(p[0]);
            case "Quarterly", "Midterm" -> mon.format(p[0]) + " to " + mon.format(p[1]) + " " + year;
            case "Annual" -> String.valueOf(year);
            default -> md.format(p[1]) + ", " + year;
        };
    }

    private static Finish finishFor(String interval) {
        return switch (interval == null ? "" : interval.toLowerCase(Locale.ROOT)) {
            case "weekly" -> RAINBOW;
            case "monthly", "quarterly", "midterm" -> GOLD;
            case "annual" -> BLACK_STARS;
            default -> SILVER;
        };
    }

    private static Ellipse2D circle(double cx, double cy, double r) {
        return new Ellipse2D.Double(cx - r, cy - r, r * 2, r * 2);
    }

    /** Evenly spaced colours along a line. */
    private static LinearGradientPaint spread(double x0, double y0, double x1, double y1, String[] colors) {
        float[] at = new float[colors.length];
        Color[] cs = new Color[colors.length];
        for (int i = 0; i < colors.length; i++) {
            at[i] = (float) i / (colors.length - 1);
            cs[i] = hex(colors[i]);
        }
        return new LinearGradientPaint((float) x0, (float) y0, (float) x1, (float) y1, at, cs);
    }

    private static void glow(Graphics2D g, double cx, double cy, double r, Color c) {
        g.setPaint(new RadialGradientPaint((float) cx, (float) cy, (float) r, new float[]{0f, 1f},
                new Color[]{c, new Color(c.getRed(), c.getGreen(), c.getBlue(), 0)}));
        g.fill(circle(cx, cy, r));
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
