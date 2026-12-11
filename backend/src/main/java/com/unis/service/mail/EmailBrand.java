package com.unis.service.mail;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What every Unis email shares: the palette, the type, the page around the
 * content, the header with the Unis logo, the button and the footer.
 *
 * <p><b>Email rules</b> (mail apps are far stricter than browsers): table
 * layout, inline styles, a 600px column that shrinks on phones, no SVG
 * (Gmail drops it), no dependence on web fonts (Inter and Instrument Serif
 * load in Apple Mail; everything else falls back to the system face), a
 * hidden preheader so the inbox preview reads well, and declared dark so mail
 * apps that respect it don't invert it.
 *
 * <p><b>The logo</b> is the Unis wordmark (the Dec 2026 redraw), in the
 * reader's theme. Mail apps can't show the app's inline SVG, so the web app
 * serves PNGs made from the same drawing (src/utils/wordmarkArt.js), at 3x for
 * sharp phone screens:
 * <ul>
 *   <li>{@code <app>/email/wordmark-<theme>-20.png} (273 x 60, shown at 91 x 20) in the header</li>
 *   <li>{@code <app>/email/wordmark-<theme>-15.png} (207 x 45, shown at 69 x 15) inside a kicker
 *       line that names Unis: "Welcome to [logo]", "Sunday on [logo]"</li>
 * </ul>
 * The header logo sits on its own dark tile, so a mail app that flips colours
 * in dark mode can't leave it on a white page. With images off, the alt text
 * reads "Unis". The link comes from {@code unis.app-base-url}.
 *
 * <p><b>Dark mode</b>, applied to the finished page by {@link #close}:
 * <ul>
 *   <li>Gmail (iPhone especially) recolours emails itself and ignores every
 *       dark-mode setting. Every background colour also gets a one-colour
 *       linear-gradient, which Gmail leaves alone, and text sits inside two
 *       blend-mode spans (screen, then difference) that undo Gmail's change to
 *       light text. The spans only switch on in Gmail ({@code u + .body}).</li>
 *   <li>Outlook.com and the Outlook apps swap colours they think are too low
 *       contrast and mark the element with data-ogsc / data-ogsb. Each colour
 *       gets a class and a rule that puts the original back.</li>
 *   <li>Outlook for Windows ignores padding on links and rounded corners, so
 *       buttons are drawn for it as a VML shape of the same size.</li>
 * </ul>
 *
 * <p>Pure Java, no Spring. The mailing address in the footer comes from
 * {@code unis.mail.postal-address}, set once at startup by EmailService.
 */
public final class EmailBrand {

    // ── Palette ──────────────────────────────────────────────────────────────
    public static final String BG = "#07080c";
    public static final String CARD = "#10131b";
    public static final String CARD_2 = "#171b26";
    public static final String LINE = "#242a3a";
    public static final String INK = "#f4f5f8";
    public static final String INK_2 = "#b6bbc8";
    public static final String INK_3 = "#7d8396";
    public static final String MUTED = "#9ba1b2";
    public static final String GOLD = "#f5c242";
    public static final String UP = "#34d399";

    public static final String FONT =
        "'Inter',-apple-system,BlinkMacSystemFont,'Segoe UI',Helvetica,Arial,sans-serif";
    public static final String SERIF =
        "'Instrument Serif',Georgia,'Times New Roman',serif";
    public static final String MONO =
        "'SF Mono',Menlo,Consolas,'Liberation Mono',monospace";

    /** Where the web app serves the logos (unis-sample/public/email/). */
    public static final String LOGO_DIR = "/email/";
    /** The header logo: the 20px cut, shown at 91 x 20. */
    public static final int LOGO_WIDTH = 91;
    public static final int LOGO_HEIGHT = 20;
    /** The logo inside a kicker line: the 15px cut, shown at 69 x 15. */
    public static final int INLINE_LOGO_WIDTH = 69;
    public static final int INLINE_LOGO_HEIGHT = 15;

    /** The content column (600) less its side padding (2 x 24): the width of a full button. */
    public static final int COLUMN_INNER = 552;

    /** Swapped for the Outlook colour rules when the page is finished. */
    private static final String OUTLOOK_RULES = "/*unis-outlook-rules*/";

    private static volatile String defaultPostalAddress = "";

    private EmailBrand() {}

    /** The mailing address shown in every footer that isn't handed one. Set at startup. */
    public static void setDefaultPostalAddress(String address) {
        defaultPostalAddress = address == null ? "" : address.trim();
    }

    /** The given address, or the configured one when it's blank. */
    public static String postalAddress(String given) {
        return given != null && !given.isBlank() ? given.trim() : defaultPostalAddress;
    }

    /** The header logo in a theme. */
    public static String logoUrl(String appBaseUrl, EmailTheme theme) {
        return logoUrl(appBaseUrl, theme, LOGO_HEIGHT);
    }

    /** The logo in a theme and cut (20 or 15). */
    public static String logoUrl(String appBaseUrl, EmailTheme theme, int cut) {
        return trimSlash(appBaseUrl) + LOGO_DIR + "wordmark-" + themeOrBlue(theme).name() + "-" + cut + ".png";
    }

    // ═════════════════════════════════════════════════════════════════════════
    // The page
    // ═════════════════════════════════════════════════════════════════════════

    /**
     * Everything before the first row: the head, the hidden preheader and the
     * 600px column. {@code mobileCss} adds an email's own phone rules (may be
     * empty). Rows then go in as {@code <tr><td class="px" …>}; finish with
     * {@link #close}.
     */
    public static void open(StringBuilder h, String subject, String preheader, String mobileCss) {
        h.append("<!doctype html><html lang=\"en\" xmlns:v=\"urn:schemas-microsoft-com:vml\" xmlns:o=\"urn:schemas-microsoft-com:office:office\"><head>")
         .append("<meta charset=\"utf-8\">")
         .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
         .append("<meta name=\"x-apple-disable-message-reformatting\">")
         .append("<meta name=\"color-scheme\" content=\"dark\">")
         .append("<meta name=\"supported-color-schemes\" content=\"dark\">")
         .append("<title>").append(esc(subject)).append("</title>")
         .append("<!--[if mso]><xml><o:OfficeDocumentSettings><o:PixelsPerInch>96</o:PixelsPerInch></o:OfficeDocumentSettings></xml><![endif]-->")
         .append("<link href=\"https://fonts.googleapis.com/css2?family=Inter:wght@400;600;700;800&family=Instrument+Serif:ital@1&display=swap\" rel=\"stylesheet\">")
         // Block one: what Gmail must keep (it drops a whole block it doesn't like).
         .append("<style>")
         .append("body{margin:0;padding:0;background:").append(BG).append(";}")
         .append("a{text-decoration:none;}")
         .append("u + .body .gs{background:#000;mix-blend-mode:screen;}")
         .append("u + .body .gd{background:#000;mix-blend-mode:difference;}")
         .append("@media (max-width:620px){")
         .append(".wrap{width:100%!important;}")
         .append(".px{padding-left:16px!important;padding-right:16px!important;}")
         .append(".h1{font-size:28px!important;line-height:34px!important;}")
         .append(".half{display:block!important;width:100%!important;padding:0 0 10px!important;}")
         .append(mobileCss == null ? "" : mobileCss)
         .append("}")
         .append("</style>")
         // Block two: declared dark, and Outlook's dark mode.
         .append("<style>")
         .append(":root{color-scheme:dark;supported-color-schemes:dark;}")
         .append(OUTLOOK_RULES)
         .append("</style></head>")
         .append("<body class=\"body\" style=\"margin:0;padding:0;background:").append(BG).append(";\" bgcolor=\"").append(BG).append("\">");

        // Hidden preheader, then spacer characters so the inbox preview
        // doesn't run on into the body text.
        if (preheader != null && !preheader.isBlank()) {
            h.append("<div style=\"display:none;max-height:0;overflow:hidden;opacity:0;mso-hide:all;\">")
             .append(esc(preheader))
             .append("&#8204;&nbsp;".repeat(60))
             .append("</div>");
        }

        h.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" bgcolor=\"").append(BG)
         .append("\" style=\"background-color:").append(BG).append(";\"><tr><td align=\"center\" style=\"padding:24px 10px 40px;\">")
         .append("<table role=\"presentation\" class=\"wrap\" width=\"600\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"width:600px;max-width:600px;\">");
    }

    /** Closes the page and applies the dark-mode guards (see the class notes). */
    public static void close(StringBuilder h) {
        h.append("</table></td></tr></table></body></html>");
        String finished = finish(h.toString());
        h.setLength(0);
        h.append(finished);
    }

    /**
     * The header: a thin bar in the theme colour, then the logo on its dark
     * tile on the left (linking home) and a small label on the right
     * ("Password reset", "Nov 2 – 8").
     */
    public static void header(StringBuilder h, String appBaseUrl, String homeHref, String rightLabel, EmailTheme theme) {
        EmailTheme t = themeOrBlue(theme);
        h.append("<tr><td class=\"px\" style=\"padding:4px 24px 22px;\">")
         .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>")
         .append("<td height=\"3\" bgcolor=\"").append(t.fill()).append("\" style=\"height:3px;line-height:3px;font-size:3px;border-radius:2px;background-color:")
         .append(t.fill()).append(";\">&nbsp;</td></tr></table></td></tr>");
        h.append("<tr><td class=\"px\" style=\"padding:0 24px 30px;\">")
         .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>")
         .append("<td align=\"left\" style=\"vertical-align:middle;\">")
         .append("<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>")
         .append("<td bgcolor=\"").append(CARD).append("\" style=\"background-color:").append(CARD)
         .append(";border:1px solid ").append(LINE).append(";border-radius:10px;padding:11px 14px;\">")
         .append("<a href=\"").append(attr(homeHref)).append("\" style=\"text-decoration:none;display:block;\">")
         .append("<img src=\"").append(attr(logoUrl(appBaseUrl, t))).append("\" width=\"").append(LOGO_WIDTH)
         .append("\" height=\"").append(LOGO_HEIGHT).append("\" alt=\"Unis\" style=\"display:block;width:").append(LOGO_WIDTH)
         .append("px;height:").append(LOGO_HEIGHT).append("px;border:0;outline:none;text-decoration:none;")
         // Styles for the alt text when images are off.
         .append(font(18, 800, INK)).append("line-height:").append(LOGO_HEIGHT).append("px;letter-spacing:-0.03em;\">")
         .append("</a></td></tr></table></td>");
        if (rightLabel != null && !rightLabel.isBlank()) {
            h.append("<td align=\"right\" style=\"vertical-align:middle;").append(font(12, 600, INK_3)).append("\">")
             .append(esc(rightLabel)).append("</td>");
        }
        h.append("</tr></table></td></tr>");
    }

    /**
     * The footer row: why they got it, a line of links (label, url pairs;
     * "Unsubscribe" is underlined), the company and the mailing address
     * ({@code postalAddress}, or the configured one when that's blank).
     */
    public static void footer(StringBuilder h, String why, List<String[]> links, String postalAddress) {
        String address = postalAddress(postalAddress);
        h.append("<tr><td class=\"px\" style=\"padding:8px 24px 0;\">")
         .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\">")
         .append("<tr><td style=\"padding:22px 0 0;border-top:1px solid ").append(LINE).append(";\">");
        if (why != null && !why.isBlank()) {
            h.append("<p style=\"margin:0 0 10px;").append(font(12, 400, INK_3)).append("line-height:18px;\">")
             .append(esc(why)).append("</p>");
        }
        if (links != null && !links.isEmpty()) {
            h.append("<p style=\"margin:0 0 10px;").append(font(12, 600, INK_3)).append("line-height:18px;\">");
            for (int i = 0; i < links.size(); i++) {
                String[] l = links.get(i);
                if (i > 0) h.append("&nbsp;&nbsp;&middot;&nbsp;&nbsp;");
                boolean unsub = "Unsubscribe".equalsIgnoreCase(l[0]);
                h.append("<a href=\"").append(attr(l[1])).append("\" style=\"color:").append(MUTED)
                 .append(";text-decoration:").append(unsub ? "underline" : "none").append(";\">").append(esc(l[0])).append("</a>");
            }
            h.append("</p>");
        }
        h.append("<p style=\"margin:0;").append(font(12, 400, INK_3)).append("line-height:18px;\">Unis Music Corporation");
        if (!address.isBlank()) {
            h.append(" &middot; ").append(esc(address));
        }
        h.append("</p></td></tr></table></td></tr>");
    }

    /** The footer as plain text. */
    public static String footerText(String why, List<String[]> links, String postalAddress) {
        String address = postalAddress(postalAddress);
        StringBuilder t = new StringBuilder();
        t.append("—\n");
        if (why != null && !why.isBlank()) t.append(why).append("\n");
        if (links != null) for (String[] l : links) t.append(l[0]).append(": ").append(l[1]).append("\n");
        t.append("Unis Music Corporation");
        if (!address.isBlank()) t.append(", ").append(address);
        return t.append("\n").toString();
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Pieces (HTML strings, for any row)
    // ═════════════════════════════════════════════════════════════════════════

    private static final Pattern UNIS_WORD = Pattern.compile("\\bUnis\\b");

    /**
     * The small line above a heading, in Instrument Serif italic and the theme
     * colour. Where it names Unis ("Welcome to Unis", "Sunday on Unis") the
     * word is drawn as the logo, in the same theme; with images off the alt
     * text reads "Unis" again.
     */
    public static String kicker(String text, EmailTheme t, String appBaseUrl) {
        EmailTheme th = themeOrBlue(t);
        StringBuilder p = new StringBuilder(400);
        p.append("<p style=\"margin:0 0 8px;font-family:").append(SERIF).append(";font-size:21px;font-style:italic;font-weight:400;")
         .append("line-height:26px;color:").append(th.ink()).append(";\">");
        Matcher m = UNIS_WORD.matcher(text == null ? "" : text);
        int at = 0;
        boolean logo = appBaseUrl != null && !appBaseUrl.isBlank();
        while (logo && m.find()) {
            p.append(guard(esc(text.substring(at, m.start()))));
            p.append("<img src=\"").append(attr(logoUrl(appBaseUrl, th, INLINE_LOGO_HEIGHT))).append("\" width=\"").append(INLINE_LOGO_WIDTH)
             .append("\" height=\"").append(INLINE_LOGO_HEIGHT).append("\" alt=\"Unis\" style=\"display:inline-block;width:").append(INLINE_LOGO_WIDTH)
             .append("px;height:").append(INLINE_LOGO_HEIGHT).append("px;border:0;outline:none;vertical-align:baseline;\">");
            at = m.end();
        }
        p.append(guard(esc(text == null ? "" : text.substring(at)))).append("</p>");
        return p.toString();
    }

    /**
     * A "bulletproof" button: a padded table cell, so it keeps its shape in
     * every mail app, and a VML shape of the same size for Outlook on Windows.
     * {@code full} makes it the width of the column.
     */
    public static String button(String url, String label, EmailTheme t, boolean full) {
        return button(url, label, t, full, full ? COLUMN_INNER : 0);
    }

    /** The same, inside a narrower box: {@code vmlWidth} is the button's width in Outlook (0 = from the label). */
    public static String button(String url, String label, EmailTheme t, boolean full, int vmlWidth) {
        EmailTheme th = themeOrBlue(t);
        return buttonCell(url, label, th.fill(), th.ring(), th.onFill(), full, vmlWidth);
    }

    /** The quieter button: outlined, for a second choice. */
    public static String outlineButton(String url, String label, boolean full) {
        return buttonCell(url, label, BG, "#3a4157", INK, full, full ? COLUMN_INNER : 0);
    }

    /** The quieter button inside a narrower box (see {@link #button(String, String, EmailTheme, boolean, int)}). */
    public static String outlineButton(String url, String label, boolean full, int vmlWidth) {
        return buttonCell(url, label, BG, "#3a4157", INK, full, vmlWidth);
    }

    private static String buttonCell(String url, String label, String bg, String border, String fg, boolean full, int vmlWidth) {
        int height = 52;
        int width = vmlWidth > 0 ? vmlWidth : Math.max(120, (int) Math.round(label.length() * 9.5) + 56);
        String vml = "<!--[if mso]>"
            + "<v:roundrect xmlns:v=\"urn:schemas-microsoft-com:vml\" xmlns:w=\"urn:schemas-microsoft-com:office:word\" href=\"" + attr(url)
            + "\" style=\"height:" + height + "px;v-text-anchor:middle;width:" + width + "px;\" arcsize=\"27%\" strokecolor=\"" + border
            + "\" fillcolor=\"" + bg + "\"><w:anchorlock/>"
            + "<center style=\"color:" + fg + ";font-family:Arial,Helvetica,sans-serif;font-size:16px;font-weight:bold;\">" + esc(label) + "</center>"
            + "</v:roundrect><![endif]-->";
        String html = "<table role=\"presentation\" " + (full ? "width=\"100%\" " : "") + "cellpadding=\"0\" cellspacing=\"0\" border=\"0\""
            + (full ? "" : " style=\"display:inline-table;\"") + "><tr>"
            + "<td align=\"center\" bgcolor=\"" + bg + "\" style=\"border-radius:14px;background-color:" + bg
            + ";border:1px solid " + border + ";\">"
            + "<a href=\"" + attr(url) + "\" style=\"display:block;padding:15px 26px;border-radius:14px;"
            + font(16, 700, fg) + "line-height:20px;text-align:center;text-decoration:none;\">" + guard(esc(label)) + "</a>"
            + "</td></tr></table>";
        return vml + "<!--[if !mso]><!-- -->" + html + "<!--<![endif]-->";
    }

    public static String font(int size, int weight, String color) {
        return "font-family:" + FONT + ";font-size:" + size + "px;font-weight:" + weight + ";color:" + color + ";";
    }

    /**
     * Text (already escaped HTML) inside Gmail's two blend-mode spans, which
     * keep light text light in Gmail's dark mode and change nothing anywhere
     * else. Never wrap an image: the blend would turn it into a negative.
     */
    public static String guard(String escapedText) {
        if (escapedText == null || escapedText.isBlank()) return escapedText == null ? "" : escapedText;
        return "<span class=\"gs\"><span class=\"gd\">" + escapedText + "</span></span>";
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Finishing: the dark-mode guards
    // ═════════════════════════════════════════════════════════════════════════

    private static final Pattern TAG = Pattern.compile("<([a-zA-Z][a-zA-Z0-9]*)(\\s[^<>]*?)?(/?)>");
    private static final Pattern STYLE = Pattern.compile("\\sstyle=\"([^\"]*)\"");
    private static final Pattern CLASS = Pattern.compile("\\sclass=\"([^\"]*)\"");
    private static final Pattern TEXT_COLOR = Pattern.compile("(?<![-\\w])color:\\s*#([0-9a-fA-F]{6}|[0-9a-fA-F]{3})\\b");
    private static final Pattern BG_COLOR = Pattern.compile("(?<![-\\w])background(?:-color)?:\\s*#([0-9a-fA-F]{6}|[0-9a-fA-F]{3})\\b");
    /** A paragraph or heading, or a link or cell holding only text. */
    private static final Pattern TEXT_BLOCK = Pattern.compile(
        "(<(p|h1|h2)(?:\\s[^<>]*)?>)(.*?)(</\\2>)|(<(a|td)(?:\\s[^<>]*)?>)([^<]*?[^\\s<][^<]*?)(</\\6>)", Pattern.DOTALL);

    /**
     * The finished page with the dark-mode guards applied: Outlook colour
     * classes and their rules, a one-colour gradient behind every background
     * colour, and Gmail's blend spans around text.
     */
    static String finish(String html) {
        int bodyAt = html.indexOf("<body");
        if (bodyAt < 0) return html;
        String head = html.substring(0, bodyAt);
        String body = html.substring(bodyAt);

        // 1. Gmail's blend spans around text with no image in it (and not already guarded).
        Matcher tb = TEXT_BLOCK.matcher(body);
        StringBuilder guarded = new StringBuilder(body.length() + 4096);
        while (tb.find()) {
            String repl;
            if (tb.group(1) != null) {
                String inner = tb.group(3);
                repl = inner.contains("<img") || inner.contains("class=\"gs\"") || inner.isBlank()
                    ? tb.group()
                    : tb.group(1) + guard(inner) + tb.group(4);
            } else {
                String inner = tb.group(7);
                repl = inner.trim().equals("&nbsp;") ? tb.group() : tb.group(5) + guard(inner) + tb.group(8);
            }
            tb.appendReplacement(guarded, Matcher.quoteReplacement(repl));
        }
        tb.appendTail(guarded);
        body = guarded.toString();

        // 2. Colour classes for Outlook, and the gradient that holds backgrounds in Gmail.
        Set<String> textColors = new LinkedHashSet<>();
        Set<String> bgColors = new LinkedHashSet<>();
        Matcher tag = TAG.matcher(body);
        StringBuilder out = new StringBuilder(body.length() + 8192);
        while (tag.find()) {
            String attrs = tag.group(2);
            if (attrs == null || !attrs.contains("style=\"")) {
                tag.appendReplacement(out, Matcher.quoteReplacement(tag.group()));
                continue;
            }
            Matcher sm = STYLE.matcher(attrs);
            if (!sm.find()) {
                tag.appendReplacement(out, Matcher.quoteReplacement(tag.group()));
                continue;
            }
            String style = sm.group(1);
            StringBuilder classes = new StringBuilder();
            Matcher cm = TEXT_COLOR.matcher(style);
            if (cm.find()) {
                String c = hex6(cm.group(1));
                textColors.add(c);
                classes.append(" oc-").append(c);
            }
            Matcher bm = BG_COLOR.matcher(style);
            String newStyle = style;
            if (bm.find()) {
                String b = hex6(bm.group(1));
                bgColors.add(b);
                classes.append(" ob-").append(b);
                if (!style.contains("background-image")) {
                    newStyle = style + (style.trim().endsWith(";") || style.isBlank() ? "" : ";")
                        + "background-image:linear-gradient(#" + b + ",#" + b + ");";
                }
            }
            String newAttrs = attrs.substring(0, sm.start()) + " style=\"" + newStyle + "\"" + attrs.substring(sm.end());
            if (classes.length() > 0) {
                Matcher klass = CLASS.matcher(newAttrs);
                if (klass.find()) {
                    newAttrs = newAttrs.substring(0, klass.start()) + " class=\"" + klass.group(1) + classes + "\"" + newAttrs.substring(klass.end());
                } else {
                    newAttrs = " class=\"" + classes.toString().trim() + "\"" + newAttrs;
                }
            }
            String rebuilt = "<" + tag.group(1) + newAttrs + tag.group(3) + ">";
            tag.appendReplacement(out, Matcher.quoteReplacement(rebuilt));
        }
        tag.appendTail(out);

        StringBuilder rules = new StringBuilder(64 * (textColors.size() + bgColors.size()));
        for (String c : textColors) {
            rules.append("[data-ogsc] .oc-").append(c).append(",.oc-").append(c).append("[data-ogsc]{color:#").append(c).append("!important;}");
        }
        for (String b : bgColors) {
            rules.append("[data-ogsb] .ob-").append(b).append(",.ob-").append(b).append("[data-ogsb]{background-color:#").append(b).append("!important;}");
        }
        return head.replace(OUTLOOK_RULES, rules.toString()) + out;
    }

    private static String hex6(String hex) {
        String h = hex.toLowerCase(Locale.US);
        if (h.length() == 3) {
            return "" + h.charAt(0) + h.charAt(0) + h.charAt(1) + h.charAt(1) + h.charAt(2) + h.charAt(2);
        }
        return h;
    }

    private static EmailTheme themeOrBlue(EmailTheme t) {
        return t == null ? EmailTheme.UNIS_BLUE : t;
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Text helpers
    // ═════════════════════════════════════════════════════════════════════════

    /** HTML text escaping. */
    public static String esc(String s) {
        if (s == null) return "";
        StringBuilder out = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    /** Attribute values: spaces in URLs encoded, then escaped. */
    public static String attr(String s) {
        return esc(s == null ? "" : s.replace(" ", "%20"));
    }

    /** A URL that is safe inside url('...') in an inline style attribute. */
    public static String cssUrl(String s) {
        return s.replace(" ", "%20").replace("'", "%27").replace("(", "%28").replace(")", "%29")
                .replace("\"", "%22").replace("&", "&amp;");
    }

    public static String trimSlash(String s) {
        return s == null ? "" : s.replaceAll("/+$", "");
    }
}
