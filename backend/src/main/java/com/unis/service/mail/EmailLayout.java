package com.unis.service.mail;

import java.util.List;

import static com.unis.service.mail.EmailBrand.*;

/**
 * Builds one Unis email from ready-made blocks, in the shared look
 * (EmailBrand): the themed logo header, a heading, text, buttons, cards and
 * the footer. Used by every email that isn't the Sunday, referral or release
 * email (those draw their own sections on the same page and pieces). A kicker
 * that names Unis ("Welcome to Unis") shows the logo in place of the word.
 *
 * <p>Callers pass plain text, never HTML; everything is escaped here. The
 * plain-text part is written alongside the HTML.
 *
 * <pre>
 * EmailLayout.Rendered mail = EmailLayout.start(app, EmailTheme.UNIS_BLUE,
 *         "Reset your Unis password", "This link works for 1 hour…", "Password reset")
 *     .intro("Password reset", "Choose a new password, Kay.", "Someone asked…")
 *     .button("Choose a new password", url)
 *     .note("The link works for 1 hour, one time.")
 *     .footer("You got this because…", List.of(), null);
 * </pre>
 */
public final class EmailLayout {

    /** Outlook's width for each of two buttons side by side: half the column less the gap. */
    private static final int HALF = (COLUMN_INNER - 10) / 2;

    /** A finished email: subject, inbox preview, HTML and plain-text parts. */
    public record Rendered(String subject, String preheader, String html, String text) {}

    private final String subject;
    private final String preheader;
    private final EmailTheme theme;
    private final String app;
    private final StringBuilder h = new StringBuilder(10_000);
    private final StringBuilder t = new StringBuilder(1_500);

    private EmailLayout(String appBaseUrl, EmailTheme theme, String subject, String preheader, String label) {
        this.subject = subject;
        this.preheader = preheader;
        this.theme = theme == null ? EmailTheme.UNIS_BLUE : theme;
        this.app = trimSlash(appBaseUrl);
        EmailBrand.open(h, subject, preheader, "");
        EmailBrand.header(h, app, app + "/", label, this.theme);
    }

    public static EmailLayout start(String appBaseUrl, EmailTheme theme, String subject, String preheader, String label) {
        return new EmailLayout(appBaseUrl, theme, subject, preheader, label);
    }

    // ── Words ────────────────────────────────────────────────────────────────

    /**
     * The opening: a small serif kicker (may be null; "Unis" in it is drawn as
     * the logo), the heading, and a lead paragraph (may be null).
     */
    public EmailLayout intro(String kicker, String heading, String lede) {
        return intro(kicker, heading, lede, false);
    }

    public EmailLayout intro(String kicker, String heading, String lede, boolean centered) {
        row(22, centered);
        if (kicker != null && !kicker.isBlank()) h.append(EmailBrand.kicker(kicker, theme, app));
        h.append("<h1 class=\"h1\" style=\"margin:0 0 12px;").append(font(32, 800, INK))
         .append("line-height:38px;letter-spacing:-0.03em;\">").append(esc(heading)).append("</h1>");
        if (lede != null && !lede.isBlank()) {
            h.append("<p style=\"margin:0;").append(font(16, 400, INK_2)).append("line-height:25px;\">").append(esc(lede)).append("</p>");
        }
        end();
        t.append(heading).append("\n\n");
        if (lede != null && !lede.isBlank()) t.append(lede).append("\n\n");
        return this;
    }

    /** A round badge above the heading: a character (★, ✓) in a colour on a deep shade of it. */
    public EmailLayout badge(String glyph, String color, String background, boolean centered) {
        row(18, centered);
        h.append("<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"")
         .append(centered ? " align=\"center\" style=\"margin:0 auto;\"" : "").append("><tr>")
         .append("<td width=\"60\" height=\"60\" align=\"center\" valign=\"middle\" bgcolor=\"").append(background)
         .append("\" style=\"width:60px;height:60px;border-radius:999px;background-color:").append(background).append(";")
         .append(font(28, 800, color)).append("line-height:60px;\">").append(esc(glyph)).append("</td></tr></table>");
        end();
        return this;
    }

    /** A small uppercase label, e.g. the award's name above "You won". */
    public EmailLayout label(String text, String color, boolean centered) {
        row(10, centered);
        h.append("<p style=\"margin:0;").append(font(12, 700, color)).append("letter-spacing:0.08em;text-transform:uppercase;\">")
         .append(esc(text)).append("</p>");
        end();
        t.append(text).append("\n");
        return this;
    }

    public EmailLayout paragraph(String text) {
        row(18, false);
        h.append("<p style=\"margin:0;").append(font(16, 400, INK_2)).append("line-height:25px;\">").append(esc(text)).append("</p>");
        end();
        t.append(text).append("\n\n");
        return this;
    }

    /** A short muted line, centred, usually right under a button ("The link works for 1 hour."). */
    public EmailLayout note(String text) {
        row(22, true);
        h.append("<p style=\"margin:-8px 0 0;").append(font(13, 400, MUTED)).append("line-height:20px;\">").append(esc(text)).append("</p>");
        end();
        t.append(text).append("\n\n");
        return this;
    }

    // ── Buttons ──────────────────────────────────────────────────────────────

    /** The main button, full width. */
    public EmailLayout button(String label, String url) {
        row(18, false);
        h.append(EmailBrand.button(url, label, theme, true));
        end();
        t.append(label).append(": ").append(url).append("\n\n");
        return this;
    }

    /** The main button and a quieter second choice, side by side (stacked on phones). */
    public EmailLayout buttons(String label, String url, String secondLabel, String secondUrl) {
        row(18, false);
        h.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>")
         .append("<td class=\"half\" width=\"50%\" valign=\"top\" style=\"width:50%;padding:0 5px 0 0;\">")
         .append(EmailBrand.button(url, label, theme, true, HALF)).append("</td>")
         .append("<td class=\"half\" width=\"50%\" valign=\"top\" style=\"width:50%;padding:0 0 0 5px;\">")
         .append(EmailBrand.outlineButton(secondUrl, secondLabel, true, HALF)).append("</td>")
         .append("</tr></table>");
        end();
        t.append(label).append(": ").append(url).append("\n");
        t.append(secondLabel).append(": ").append(secondUrl).append("\n\n");
        return this;
    }

    /** A quieter, outlined button on its own. */
    public EmailLayout outlineButton(String label, String url) {
        row(18, false);
        h.append(EmailBrand.outlineButton(url, label, true));
        end();
        t.append(label).append(": ").append(url).append("\n\n");
        return this;
    }

    /** "Button not working? Paste this into your browser:" and the link, for security emails. */
    public EmailLayout linkFallback(String url) {
        row(18, false);
        h.append("<p style=\"margin:0 0 8px;").append(font(13, 400, MUTED)).append("line-height:20px;\">Button not working? Paste this into your browser:</p>")
         .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>")
         .append("<td bgcolor=\"").append(CARD).append("\" style=\"background-color:").append(CARD).append(";border:1px solid ").append(LINE)
         .append(";border-radius:10px;padding:12px 14px;font-family:").append(MONO).append(";font-size:12px;line-height:18px;color:")
         .append(theme.ink()).append(";word-break:break-all;\">")
         .append("<a href=\"").append(attr(url)).append("\" style=\"color:").append(theme.ink()).append(";text-decoration:none;word-break:break-all;\">")
         .append(esc(url)).append("</a></td></tr></table>");
        end();
        return this;
    }

    // ── Cards ────────────────────────────────────────────────────────────────

    /** A card with a character on the left (✓, i) and a bold title over a line of text. */
    public EmailLayout callout(String glyph, String glyphColor, String title, String body) {
        row(18, false);
        cardOpen("18px");
        h.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>")
         .append("<td width=\"34\" valign=\"top\" style=\"width:34px;").append(font(18, 800, glyphColor)).append("line-height:22px;\">")
         .append(esc(glyph)).append("</td><td valign=\"top\">");
        if (title != null && !title.isBlank()) {
            h.append("<p style=\"margin:0 0 4px;").append(font(14, 700, INK)).append("line-height:21px;\">").append(esc(title)).append("</p>");
        }
        h.append("<p style=\"margin:0;").append(font(14, 400, INK_2)).append("line-height:21px;\">").append(esc(body)).append("</p>")
         .append("</td></tr></table>");
        cardClose();
        end();
        if (title != null && !title.isBlank()) t.append(title).append(" ");
        t.append(body).append("\n\n");
        return this;
    }

    /** A card with a title and numbered steps. */
    public EmailLayout steps(String title, List<String> items) {
        row(18, false);
        cardOpen("18px 18px 6px");
        h.append("<p style=\"margin:0 0 14px;").append(font(13, 700, INK)).append("\">").append(esc(title)).append("</p>");
        int n = 1;
        for (String s : items) {
            h.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"margin:0 0 12px;\"><tr>")
             .append("<td width=\"38\" valign=\"top\" style=\"width:38px;\">")
             .append("<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>")
             .append("<td width=\"26\" height=\"26\" align=\"center\" valign=\"middle\" bgcolor=\"").append(theme.tint())
             .append("\" style=\"width:26px;height:26px;border-radius:999px;background-color:").append(theme.tint()).append(";")
             .append(font(13, 800, theme.ink())).append("line-height:26px;\">").append(n).append("</td></tr></table></td>")
             .append("<td valign=\"top\" style=\"padding-top:3px;").append(font(14, 400, INK_2)).append("line-height:20px;\">")
             .append(esc(s)).append("</td></tr></table>");
            t.append(n).append(". ").append(s).append("\n");
            n++;
        }
        cardClose();
        end();
        t.append("\n");
        return this;
    }

    /** A card of label / value rows (a receipt). {@code rows}: {label, value} or {label, value, valueColor}. */
    public EmailLayout details(List<String[]> rows) {
        row(18, false);
        cardOpen("4px 18px");
        for (int i = 0; i < rows.size(); i++) {
            String[] r = rows.get(i);
            String color = r.length > 2 && r[2] != null ? r[2] : INK;
            String border = i < rows.size() - 1 ? "border-bottom:1px solid " + LINE + ";" : "";
            h.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"").append(border).append("\"><tr>")
             .append("<td valign=\"top\" style=\"padding:14px 0;").append(font(14, 400, MUTED)).append("\">").append(esc(r[0])).append("</td>")
             .append("<td align=\"right\" valign=\"top\" style=\"padding:14px 0 14px 12px;").append(font(14, 600, color)).append("\">")
             .append(esc(r[1])).append("</td></tr></table>");
            t.append(r[0]).append(": ").append(r[1]).append("\n");
        }
        cardClose();
        end();
        t.append("\n");
        return this;
    }

    /** A dashed box with a code to share: label, the code big, a line under it. */
    public EmailLayout codeBox(String label, String code, String caption) {
        row(18, true);
        h.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>")
         .append("<td align=\"center\" style=\"border:1px dashed #4a5168;border-radius:16px;padding:18px;\">")
         .append("<p style=\"margin:0 0 8px;").append(font(12, 600, MUTED)).append("\">").append(esc(label)).append("</p>")
         .append("<p style=\"margin:0 0 8px;font-family:").append(MONO).append(";font-size:24px;font-weight:700;letter-spacing:0.12em;color:")
         .append(INK).append(";\">").append(esc(code)).append("</p>");
        if (caption != null && !caption.isBlank()) {
            h.append("<p style=\"margin:0;").append(font(13, 400, MUTED)).append("line-height:20px;\">").append(esc(caption)).append("</p>");
        }
        h.append("</td></tr></table>");
        end();
        t.append(label).append(": ").append(code).append("\n");
        if (caption != null && !caption.isBlank()) t.append(caption).append("\n");
        t.append("\n");
        return this;
    }

    /** Two cards side by side (stacked on phones), each a coloured title over a few lines. */
    public EmailLayout twoLists(String leftTitle, String leftColor, List<String> left,
                                String rightTitle, String rightColor, List<String> right) {
        row(18, false);
        h.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>");
        listCell(leftTitle, leftColor, left, "0 5px 0 0");
        listCell(rightTitle, rightColor, right, "0 0 0 5px");
        h.append("</tr></table>");
        end();
        t.append(leftTitle).append(": ").append(String.join(", ", left)).append("\n");
        t.append(rightTitle).append(": ").append(String.join(", ", right)).append("\n\n");
        return this;
    }

    private void listCell(String title, String color, List<String> lines, String padding) {
        h.append("<td class=\"half\" width=\"50%\" valign=\"top\" style=\"width:50%;padding:").append(padding).append(";\">")
         .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>")
         .append("<td bgcolor=\"").append(CARD).append("\" style=\"background-color:").append(CARD).append(";border:1px solid ").append(LINE)
         .append(";border-radius:16px;padding:16px;\">")
         .append("<p style=\"margin:0 0 8px;").append(font(12, 700, color)).append("\">").append(esc(title)).append("</p>")
         .append("<p style=\"margin:0;").append(font(14, 400, "#d5d8e0")).append("line-height:22px;\">");
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) h.append("<br>");
            h.append(esc(lines.get(i)));
        }
        h.append("</p></td></tr></table></td>");
    }

    /**
     * A date card: a tinted day tile (SAT / 7) beside the date and time, then
     * the place and any notes as rows under it.
     */
    public EmailLayout eventCard(String dayShort, String dayNumber, String dateLine, String timeLine,
                                 String place, String notes) {
        row(18, false);
        h.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" bgcolor=\"").append(CARD)
         .append("\" style=\"background-color:").append(CARD).append(";border:1px solid ").append(LINE).append(";border-radius:20px;\">")
         .append("<tr><td style=\"padding:18px;\">")
         .append("<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>")
         .append("<td width=\"64\" align=\"center\" valign=\"middle\" bgcolor=\"").append(theme.tint())
         .append("\" style=\"width:64px;border-radius:14px;background-color:").append(theme.tint()).append(";padding:10px 0;\">")
         .append("<p style=\"margin:0;").append(font(11, 700, theme.ink())).append("letter-spacing:0.08em;\">").append(esc(dayShort)).append("</p>")
         .append("<p style=\"margin:0;").append(font(26, 800, INK)).append("line-height:30px;\">").append(esc(dayNumber)).append("</p></td>")
         .append("<td valign=\"middle\" style=\"padding-left:16px;\">")
         .append("<p style=\"margin:0 0 4px;").append(font(17, 700, INK)).append("\">").append(esc(dateLine)).append("</p>")
         .append("<p style=\"margin:0;").append(font(14, 400, MUTED)).append("\">").append(esc(timeLine)).append("</p>")
         .append("</td></tr></table></td></tr>");
        eventRow("Meet at", place);
        eventRow("Notes", notes);
        h.append("</table>");
        end();
        t.append(dateLine).append(", ").append(timeLine).append("\n");
        if (place != null && !place.isBlank()) t.append("Meet at ").append(place).append("\n");
        if (notes != null && !notes.isBlank()) t.append(notes).append("\n");
        t.append("\n");
        return this;
    }

    private void eventRow(String label, String value) {
        if (value == null || value.isBlank()) return;
        h.append("<tr><td style=\"padding:14px 18px;border-top:1px solid ").append(LINE).append(";\">")
         .append("<p style=\"margin:0 0 2px;").append(font(12, 700, theme.ink())).append("\">").append(esc(label)).append("</p>")
         .append("<p style=\"margin:0;").append(font(14, 400, "#d5d8e0")).append("line-height:21px;\">").append(esc(value)).append("</p>")
         .append("</td></tr>");
    }

    /** A block drawn by the caller with EmailBrand's pieces, plus its plain-text version. */
    public EmailLayout raw(String html, String text) {
        row(18, false);
        h.append(html);
        end();
        if (text != null && !text.isBlank()) t.append(text).append("\n\n");
        return this;
    }

    // ── Finish ───────────────────────────────────────────────────────────────

    /**
     * The footer, then the finished email. {@code links}: label / url pairs
     * ("Unsubscribe" is underlined); {@code postalAddress} may be blank, and
     * then the configured mailing address is used.
     */
    public Rendered footer(String why, List<String[]> links, String postalAddress) {
        EmailBrand.footer(h, why, links, postalAddress);
        EmailBrand.close(h);
        t.append(EmailBrand.footerText(why, links, postalAddress));
        return new Rendered(subject, preheader, h.toString(), t.toString());
    }

    public EmailTheme theme() {
        return theme;
    }

    // ── Rows ─────────────────────────────────────────────────────────────────

    private void row(int bottom, boolean centered) {
        h.append("<tr><td class=\"px\"").append(centered ? " align=\"center\"" : "")
         .append(" style=\"padding:0 24px ").append(bottom).append("px;").append(centered ? "text-align:center;" : "").append("\">");
    }

    private void end() {
        h.append("</td></tr>");
    }

    private void cardOpen(String padding) {
        h.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" bgcolor=\"").append(CARD)
         .append("\" style=\"background-color:").append(CARD).append(";border:1px solid ").append(LINE).append(";border-radius:16px;\">")
         .append("<tr><td style=\"padding:").append(padding).append(";\">");
    }

    private void cardClose() {
        h.append("</td></tr></table>");
    }
}
