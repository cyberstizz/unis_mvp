package com.unis.service.mail;

import java.util.List;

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
 * <p><b>The logo</b> is a PNG, not SVG, served by the web app at
 * {@code <app>/email/unis-wordmark.png}. It sits on its own dark tile, so a
 * mail app that flips colours in dark mode can't leave a white logo on a
 * white page. The link comes from {@code unis.app-base-url}
 * (UNIS_APP_BASE_URL in Railway). When images are blocked, the alt text
 * shows "Unis".
 *
 * <p>Pure Java, no Spring.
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

    /** Where the web app serves the logo (unis-sample/public/email/unis-wordmark.png). */
    public static final String LOGO_PATH = "/email/unis-wordmark.png";
    /** Shown size. The file is 408 x 96, so 3.4x for sharp phone screens. */
    public static final int LOGO_WIDTH = 102;
    public static final int LOGO_HEIGHT = 24;

    private EmailBrand() {}

    public static String logoUrl(String appBaseUrl) {
        return trimSlash(appBaseUrl) + LOGO_PATH;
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
        h.append("<!doctype html><html lang=\"en\"><head>")
         .append("<meta charset=\"utf-8\">")
         .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
         .append("<meta name=\"x-apple-disable-message-reformatting\">")
         .append("<meta name=\"color-scheme\" content=\"dark\">")
         .append("<meta name=\"supported-color-schemes\" content=\"dark\">")
         .append("<title>").append(esc(subject)).append("</title>")
         .append("<link href=\"https://fonts.googleapis.com/css2?family=Inter:wght@400;600;700;800&family=Instrument+Serif:ital@1&display=swap\" rel=\"stylesheet\">")
         .append("<style>")
         .append(":root{color-scheme:dark;supported-color-schemes:dark;}")
         .append("body{margin:0;padding:0;background:").append(BG).append(";}")
         .append("a{text-decoration:none;}")
         .append("@media (max-width:620px){")
         .append(".wrap{width:100%!important;}")
         .append(".px{padding-left:16px!important;padding-right:16px!important;}")
         .append(".h1{font-size:28px!important;line-height:34px!important;}")
         .append(".half{display:block!important;width:100%!important;padding:0 0 10px!important;}")
         .append(mobileCss == null ? "" : mobileCss)
         .append("}")
         .append("</style></head>")
         .append("<body style=\"margin:0;padding:0;background:").append(BG).append(";\" bgcolor=\"").append(BG).append("\">");

        // Hidden preheader, then spacer characters so the inbox preview
        // doesn't run on into the body text.
        if (preheader != null && !preheader.isBlank()) {
            h.append("<div style=\"display:none;max-height:0;overflow:hidden;opacity:0;mso-hide:all;\">")
             .append(esc(preheader))
             .append("&#8204;&nbsp;".repeat(60))
             .append("</div>");
        }

        h.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" bgcolor=\"").append(BG)
         .append("\" style=\"background:").append(BG).append(";\"><tr><td align=\"center\" style=\"padding:24px 10px 40px;\">")
         .append("<table role=\"presentation\" class=\"wrap\" width=\"600\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"width:600px;max-width:600px;\">");
    }

    public static void close(StringBuilder h) {
        h.append("</table></td></tr></table></body></html>");
    }

    /**
     * The header row: the logo on its dark tile on the left (linking home), a
     * small label on the right ("Password reset", "Nov 2 – 8").
     */
    public static void header(StringBuilder h, String appBaseUrl, String homeHref, String rightLabel) {
        h.append("<tr><td class=\"px\" style=\"padding:4px 24px 30px;\">")
         .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>")
         .append("<td align=\"left\" style=\"vertical-align:middle;\">")
         .append("<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>")
         .append("<td bgcolor=\"").append(CARD).append("\" style=\"background-color:").append(CARD)
         .append(";border:1px solid ").append(LINE).append(";border-radius:10px;padding:9px 13px;\">")
         .append("<a href=\"").append(attr(homeHref)).append("\" style=\"text-decoration:none;display:block;\">")
         .append("<img src=\"").append(attr(logoUrl(appBaseUrl))).append("\" width=\"").append(LOGO_WIDTH)
         .append("\" height=\"").append(LOGO_HEIGHT).append("\" alt=\"Unis\" style=\"display:block;width:").append(LOGO_WIDTH)
         .append("px;height:").append(LOGO_HEIGHT).append("px;border:0;outline:none;text-decoration:none;")
         // Styles for the alt text when images are off.
         .append(font(20, 800, INK)).append("line-height:").append(LOGO_HEIGHT).append("px;letter-spacing:-0.03em;\">")
         .append("</a></td></tr></table></td>");
        if (rightLabel != null && !rightLabel.isBlank()) {
            h.append("<td align=\"right\" style=\"vertical-align:middle;").append(font(12, 600, INK_3)).append("\">")
             .append(esc(rightLabel)).append("</td>");
        }
        h.append("</tr></table></td></tr>");
    }

    /**
     * The footer row: why they got it, a line of links (label, url pairs; the
     * last one underlined when it's "Unsubscribe"), the company and, when set,
     * the mailing address.
     */
    public static void footer(StringBuilder h, String why, List<String[]> links, String postalAddress) {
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
        h.append("<p style=\"margin:0;").append(font(11, 400, INK_3)).append("line-height:16px;\">Unis Music Corporation");
        if (postalAddress != null && !postalAddress.isBlank()) {
            h.append("<br>").append(esc(postalAddress.trim()));
        }
        h.append("</p></td></tr></table></td></tr>");
    }

    /** The footer as plain text. */
    public static String footerText(String why, List<String[]> links, String postalAddress) {
        StringBuilder t = new StringBuilder();
        t.append("—\n");
        if (why != null && !why.isBlank()) t.append(why).append("\n");
        if (links != null) for (String[] l : links) t.append(l[0]).append(": ").append(l[1]).append("\n");
        t.append("Unis Music Corporation");
        if (postalAddress != null && !postalAddress.isBlank()) t.append(", ").append(postalAddress.trim());
        return t.append("\n").toString();
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Pieces (HTML strings, for any row)
    // ═════════════════════════════════════════════════════════════════════════

    /** The small line above a heading, in Instrument Serif italic and the theme colour. */
    public static String kicker(String text, EmailTheme t) {
        return "<p style=\"margin:0 0 8px;font-family:" + SERIF + ";font-size:21px;font-style:italic;font-weight:400;"
            + "line-height:26px;color:" + t.ink() + ";\">" + esc(text) + "</p>";
    }

    /**
     * A "bulletproof" button: a padded table cell, so it keeps its shape in
     * every mail app. {@code full} makes it the width of the column.
     */
    public static String button(String url, String label, EmailTheme t, boolean full) {
        return buttonCell(url, label, t.fill(), t.fill(), t.onFill(), full);
    }

    /** The quieter button: outlined, for a second choice. */
    public static String outlineButton(String url, String label, boolean full) {
        return buttonCell(url, label, BG, "#3a4157", INK, full);
    }

    private static String buttonCell(String url, String label, String bg, String border, String fg, boolean full) {
        return "<table role=\"presentation\" " + (full ? "width=\"100%\" " : "") + "cellpadding=\"0\" cellspacing=\"0\" border=\"0\""
            + (full ? "" : " style=\"display:inline-table;\"") + "><tr>"
            + "<td align=\"center\" bgcolor=\"" + bg + "\" style=\"border-radius:14px;background-color:" + bg
            + ";border:1px solid " + border + ";\">"
            + "<a href=\"" + attr(url) + "\" style=\"display:block;padding:15px 26px;border-radius:14px;"
            + font(16, 700, fg) + "line-height:20px;text-align:center;text-decoration:none;\">" + esc(label) + "</a>"
            + "</td></tr></table>";
    }

    public static String font(int size, int weight, String color) {
        return "font-family:" + FONT + ";font-size:" + size + "px;font-weight:" + weight + ";color:" + color + ";";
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
