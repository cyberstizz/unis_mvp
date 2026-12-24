package com.unis.service.digest;

import com.unis.service.digest.WeeklyDigestRenderer.Rendered;
import com.unis.service.mail.EmailBrand;
import com.unis.service.mail.EmailTheme;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.unis.service.mail.EmailBrand.*;

/**
 * The Sunday email while Unis is still closed. No rankings: the opening day,
 * the reader's own invite code, and ready-made ways to share it.
 * WeeklyDigestService sends this one until launch day (unis.launch-date) and
 * the normal rankings email from then on.
 *
 * <p>The look is the campaign's: the two night photos of Harlem from the
 * marketing sites, the "Harlem decides what plays next" line from the Coming
 * soon page, and the reader's code drawn as a ticket in their theme colour.
 *
 * <p>The photos are served by the web app from {@code /email/}
 * (unis-sample/public/email/). Their edges fade to the page colour, so the
 * words over them stay readable, also with images off.
 */
public final class PrelaunchSundayEmail {

    /**
     * @param inviteCode  the reader's referral code; blank leaves the ticket and share buttons out
     * @param joined      people already in with that code
     * @param visitorCity set for members outside Harlem ("Dallas"), else null
     * @param today       today in Harlem
     */
    public record Data(String name, boolean artist, String inviteCode, int joined, String visitorCity,
                       LocalDate today, LocalDate launchDate,
                       String appBaseUrl, String unsubscribeUrl, String postalAddress, String theme) {}

    private static final String UTM = "?utm_source=unis_weekly&utm_medium=email&utm_campaign=prelaunch";
    private static final String HERO = "harlem-viaduct-night.jpg";
    private static final String CLOSER = "harlem-graham-court-night.jpg";

    private PrelaunchSundayEmail() {}

    // ═════════════════════════════════════════════════════════════════════════
    public static Rendered render(Data d) {
        boolean code = hasCode(d);
        String subject = countdown(d) + " until Harlem decides what plays next";
        String preheader = "Unis opens " + openingDay(d) + "."
            + (code ? " Your invite code is inside. Send it to your people." : "");

        StringBuilder h = new StringBuilder(24_000);
        EmailBrand.open(h, subject, preheader,
            ".hero{height:500px!important;}"
            + ".heroname{font-size:38px!important;line-height:40px!important;}"
            + ".closer{height:380px!important;}"
            + ".tk{padding-left:20px!important;padding-right:20px!important;}"
            + ".code{font-size:" + codeSize(d.inviteCode(), true) + "px!important;}"
            + ".joinlink{font-size:" + linkSize(d, true) + "px!important;}"
            + ".pct{font-size:28px!important;line-height:34px!important;}");
        EmailBrand.header(h, d.appBaseUrl(), link(d, "/"), countdown(d) + " to go", th(d));
        hero(h, d);
        letter(h, d);
        if (code) {
            ticket(h, d);
            share(h, d);
            comesBack(h, d);
        }
        closer(h, d);
        EmailBrand.footer(h, why(), links(d), d.postalAddress());
        EmailBrand.close(h);
        return new Rendered(subject, preheader, h.toString(), plainText(d));
    }

    // ── Words ─────────────────────────────────────────────────────────────────

    /** "5 days", "1 day". */
    private static String countdown(Data d) {
        long days = Math.max(1, ChronoUnit.DAYS.between(d.today(), d.launchDate()));
        return days + (days == 1 ? " day" : " days");
    }

    /** "New Year’s Day", or "January 8" if the date ever moves. */
    private static String openingDay(Data d) {
        LocalDate l = d.launchDate();
        return l.getDayOfYear() == 1 ? "New Year’s Day" : date(l, "MMMM d");
    }

    private static String weekday(Data d) {
        return date(d.launchDate(), "EEEE");
    }

    private static String opening(Data d) {
        String where = d.visitorCity() != null
            ? "On " + weekday(d) + ", Unis opens in Harlem first. Harlem artists put up their songs, Harlem votes, and a new number one is named every day. "
                + "You can listen and vote Unis-wide from " + d.visitorCity() + ", and everyone who joins from there makes the case for opening it next."
            : "On " + weekday(d) + ", Harlem gets its own music charts. Harlem artists put up their songs, Harlem votes, and a new number one is named every day, "
                + "Uptown and Downtown.";
        return "Morning, " + name(d) + ". You got in before the doors opened. " + where;
    }

    private static String ask(Data d) {
        if (!hasCode(d)) return "Until then, tell your people it’s coming.";
        return "Unis is invite-only. Nobody gets in without a code, and you’re holding one."
            + (d.artist() && d.visitorCity() == null ? " Bring your people in now, and they can vote for you from day one." : "");
    }

    private static String joinedLine(Data d) {
        if (d.joined() == 1) return "1 person is already in with your code. Who’s next?";
        if (d.joined() > 1) return d.joined() + " people are already in with your code. Who’s next?";
        return "Nobody has used your code yet. Who gets it first?";
    }

    private static String shareMessage(Data d) {
        return "Harlem is getting its own music app on " + openingDay(d)
            + ". Our artists, our votes, and a new number one every day. You need an invite to get in, so here’s mine:";
    }

    private static final String SHARE_TERMS =
        "It’s paid from what Unis takes in, so it starts small and grows as people listen. Your phone number and theirs both have to be verified.";

    private static String why() {
        return "You’re getting this because you signed up for Unis before it opened. It arrives Sunday mornings.";
    }

    // ── Sections ──────────────────────────────────────────────────────────────

    /** The Riverside Drive viaduct at night, light at the end, with the line over it. */
    private static void hero(StringBuilder h, Data d) {
        photo(h, d, HERO, "hero", 620, "bottom");
        h.append("<td align=\"center\" style=\"padding:0 24px 10px;text-align:center;\">")
         .append("<p style=\"margin:0 0 10px;font-family:").append(SERIF).append(";font-size:26px;font-style:italic;font-weight:400;line-height:30px;color:")
         .append(GOLD).append(";\">").append(esc("Opening " + openingDay(d))).append("</p>")
         .append("<h1 class=\"heroname\" style=\"margin:0 0 16px;").append(font(52, 800, INK))
         .append("line-height:54px;letter-spacing:-0.04em;\">Harlem decides<br>what plays next.</h1>")
         .append("<p style=\"margin:0;").append(font(17, 600, INK)).append("line-height:24px;\">")
         .append(esc(date(d.launchDate(), "EEEE, MMMM d"))).append("</p>");
        photoEnd(h);
    }

    private static void letter(StringBuilder h, Data d) {
        h.append("<tr><td class=\"px\" style=\"padding:26px 24px 28px;\">")
         .append("<p style=\"margin:0 0 14px;").append(font(17, 400, "#d5d8e0")).append("line-height:27px;\">").append(esc(opening(d))).append("</p>")
         .append("<p style=\"margin:0;").append(font(17, 700, INK)).append("line-height:27px;\">").append(esc(ask(d))).append("</p>")
         .append("</td></tr>");
    }

    /** The reader's code as a ticket: solid theme colour, punched at the tear line. */
    private static void ticket(StringBuilder h, Data d) {
        EmailTheme t = th(d);
        String on = t.onFill();
        h.append("<tr><td class=\"px\" style=\"padding:0 24px 14px;\">")
         .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" bgcolor=\"").append(t.fill())
         .append("\" style=\"border-radius:24px;background-color:").append(t.fill()).append(";\">")
         // The invite
         .append("<tr><td class=\"tk\" align=\"center\" style=\"padding:32px 30px 24px;text-align:center;\">")
         .append("<p style=\"margin:0 0 10px;font-family:").append(SERIF).append(";font-size:23px;font-style:italic;font-weight:400;line-height:28px;color:")
         .append(on).append(";\">Your invite to give</p>")
         .append("<p class=\"code\" style=\"margin:0 0 12px;font-family:").append(MONO).append(";font-size:").append(codeSize(d.inviteCode(), false))
         .append("px;font-weight:700;line-height:1.25;letter-spacing:0.02em;word-break:break-all;color:").append(on).append(";\">")
         .append(esc(d.inviteCode().trim())).append("</p>")
         .append("<p class=\"joinlink\" style=\"margin:0;").append(font(linkSize(d, false), 600, on)).append("line-height:22px;word-break:break-all;\"><a href=\"").append(attr(joinUrl(d)))
         .append("\" style=\"color:").append(on).append(";text-decoration:underline;\">").append(esc(shownUrl(d))).append("</a></p>")
         .append("</td></tr>");
        // The tear line: a half circle punched out of each side
        h.append("<tr><td><table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>");
        punch(h, "0 14px 14px 0");
        h.append("<td style=\"padding:0 8px;\"><table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>")
         .append("<td style=\"border-top:2px dashed ").append(on).append(";height:0;font-size:0;line-height:0;opacity:0.55;\">&nbsp;</td></tr></table></td>");
        punch(h, "14px 0 0 14px");
        h.append("</tr></table></td></tr>");
        // The stub
        h.append("<tr><td class=\"tk\" style=\"padding:18px 30px 26px;\">")
         .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>");
        stub(h, "Opens", date(d.launchDate(), "EEE, MMM d"), "left", on);
        stub(h, "Where", "Harlem", "center", on);
        stub(h, "Entry", "Free", "right", on);
        h.append("</tr></table></td></tr></table></td></tr>");

        h.append("<tr><td class=\"px\" align=\"center\" style=\"padding:0 24px 34px;text-align:center;\">")
         .append("<p style=\"margin:0;").append(font(14, 600, t.ink())).append("line-height:21px;\">").append(esc(joinedLine(d))).append("</p>")
         .append("</td></tr>");
    }

    private static void punch(StringBuilder h, String radius) {
        h.append("<td width=\"14\" height=\"28\" bgcolor=\"").append(BG).append("\" style=\"width:14px;height:28px;font-size:0;line-height:0;border-radius:")
         .append(radius).append(";background-color:").append(BG).append(";\">&nbsp;</td>");
    }

    private static void stub(StringBuilder h, String label, String value, String align, String color) {
        h.append("<td width=\"33%\" align=\"").append(align).append("\" valign=\"top\" style=\"width:33%;text-align:").append(align).append(";\">")
         .append("<p style=\"margin:0 0 2px;").append(font(13, 400, color)).append("line-height:18px;\">").append(label).append("</p>")
         .append("<p style=\"margin:0;").append(font(17, 800, color)).append("line-height:23px;letter-spacing:-0.01em;white-space:nowrap;\">")
         .append(esc(value)).append("</p></td>");
    }

    /** The message, already written, and four ways to send it. */
    private static void share(StringBuilder h, Data d) {
        String message = shareMessage(d);
        String url = joinUrl(d);
        String all = message + " " + url;
        int half = (COLUMN_INNER - 10) / 2;

        h.append("<tr><td class=\"px\" style=\"padding:0 24px 14px;\">")
         .append("<h2 style=\"margin:0 0 6px;").append(font(26, 800, INK)).append("line-height:32px;letter-spacing:-0.03em;\">Send it to five people today.</h2>")
         .append("<p style=\"margin:0 0 16px;").append(font(16, 400, INK_2)).append("line-height:24px;\">")
         .append("We wrote the message. Copy it into a text or a group chat, or tap a button.</p>")
         .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>")
         .append("<td bgcolor=\"").append(CARD_2).append("\" style=\"background-color:").append(CARD_2)
         .append(";border-radius:20px 20px 20px 6px;padding:18px 20px;\">")
         .append("<p style=\"margin:0;").append(font(16, 400, INK)).append("line-height:25px;\">").append(esc(message)).append(" <a href=\"").append(attr(url))
         .append("\" style=\"color:").append(th(d).ink()).append(";text-decoration:none;word-break:break-all;\">").append(esc(shownUrl(d))).append("</a></p>")
         .append("</td></tr></table></td></tr>");

        h.append("<tr><td class=\"px\" style=\"padding:0 24px 34px;\">")
         .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>")
         .append("<td width=\"50%\" style=\"width:50%;padding:0 5px 10px 0;\">")
         .append(EmailBrand.button("https://www.facebook.com/sharer/sharer.php?u=" + enc(url), "Facebook", th(d), true, half)).append("</td>")
         .append("<td width=\"50%\" style=\"width:50%;padding:0 0 10px 5px;\">")
         .append(EmailBrand.button("https://wa.me/?text=" + enc(all), "WhatsApp", th(d), true, half)).append("</td>")
         .append("</tr><tr>")
         .append("<td width=\"50%\" style=\"width:50%;padding:0 5px 0 0;\">")
         .append(EmailBrand.outlineButton("https://twitter.com/intent/tweet?text=" + enc(all), "X", true, half)).append("</td>")
         .append("<td width=\"50%\" style=\"width:50%;padding:0 0 0 5px;\">")
         .append(EmailBrand.outlineButton("mailto:?subject=" + enc("Your invite to Unis") + "&body=" + enc(all), "Email", true, half)).append("</td>")
         .append("</tr></table></td></tr>");
    }

    /** The referral share, in the app's own numbers. */
    private static void comesBack(StringBuilder h, Data d) {
        h.append("<tr><td class=\"px\" style=\"padding:0 24px 34px;\">")
         .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" bgcolor=\"").append(CARD)
         .append("\" style=\"background-color:").append(CARD).append(";border:1px solid ").append(LINE).append(";border-radius:20px;\">")
         .append("<tr><td class=\"tk\" style=\"padding:24px 24px 6px;\">")
         .append("<h2 style=\"margin:0 0 6px;").append(font(20, 800, INK)).append("line-height:26px;letter-spacing:-0.02em;\">When they listen, you earn.</h2>")
         .append("<p style=\"margin:0;").append(font(15, 400, INK_2)).append("line-height:23px;\">")
         .append("Every month, Unis shares part of what it takes in, based on listening. When people in your chain listen, part of their share is yours:</p>")
         .append("</td></tr>");
        level(h, "10%", "from each person you invite", true);
        level(h, "5%", "from each person they invite", false);
        level(h, "2%", "from each person one step after that", false);
        h.append("<tr><td class=\"tk\" style=\"padding:14px 24px 22px;border-top:1px solid ").append(LINE).append(";\">")
         .append("<p style=\"margin:0;").append(font(13, 400, MUTED)).append("line-height:20px;\">").append(esc(SHARE_TERMS)).append("</p>")
         .append("</td></tr></table></td></tr>");
    }

    private static void level(StringBuilder h, String pct, String text, boolean first) {
        h.append("<tr><td class=\"tk\" style=\"padding:").append(first ? "10px" : "0").append(" 24px 0;\">")
         .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"")
         .append(first ? "" : " style=\"border-top:1px solid " + LINE + ";\"").append("><tr>")
         .append("<td class=\"pct\" width=\"92\" valign=\"middle\" style=\"width:92px;padding:12px 0;").append(font(first ? 34 : 26, 800, GOLD))
         .append("line-height:40px;letter-spacing:-0.03em;\">").append(pct).append("</td>")
         .append("<td valign=\"middle\" style=\"padding:12px 0;").append(font(15, 600, INK)).append("line-height:21px;\">").append(text).append("</td>")
         .append("</tr></table></td></tr>");
    }

    /** Graham Court at night, "See you Friday." in the sky above it. */
    private static void closer(StringBuilder h, Data d) {
        photo(h, d, CLOSER, "closer", 624, "top");
        h.append("<td align=\"center\" style=\"padding:22px 24px 0;text-align:center;\">")
         .append("<p style=\"margin:0 0 6px;").append(font(34, 800, INK)).append("line-height:40px;letter-spacing:-0.03em;\">")
         .append(esc("See you " + weekday(d) + ".")).append("</p>")
         .append("<p style=\"margin:0;").append(font(15, 400, "#d5d8e0")).append("line-height:22px;\">We’ll email you when the doors open.</p>");
        photoEnd(h);
        h.append("<tr><td class=\"px\" align=\"center\" style=\"padding:20px 24px 30px;\">")
         .append(EmailBrand.outlineButton(link(d, "/features"), "See everything Unis does", true)).append("</td></tr>");
    }

    /** A photo the full width of the column, with the caller's cell laid over it. */
    private static void photo(StringBuilder h, Data d, String file, String css, int height, String valign) {
        String url = trimSlash(d.appBaseUrl()) + LOGO_DIR + file;
        h.append("<tr><td class=\"").append(css).append("\" height=\"").append(height).append("\" valign=\"").append(valign)
         .append("\" bgcolor=\"").append(BG).append("\" background=\"").append(attr(url)).append("\" style=\"height:").append(height)
         .append("px;background-color:").append(BG).append(";background-image:url('").append(cssUrl(url))
         .append("');background-size:cover;background-position:center;background-repeat:no-repeat;\">")
         .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>");
    }

    private static void photoEnd(StringBuilder h) {
        h.append("</td></tr></table></td></tr>");
    }

    // ── Pieces ────────────────────────────────────────────────────────────────

    private static boolean hasCode(Data d) {
        return d.inviteCode() != null && !d.inviteCode().isBlank();
    }

    /** Codes are the username plus six characters, so long names get smaller type to stay on one line. */
    private static int codeSize(String code, boolean phone) {
        int n = code == null ? 0 : code.trim().length();
        int room = phone ? 290 : 480;
        return Math.max(15, Math.min(phone ? 30 : 38, (int) (room / (Math.max(1, n) * 0.63))));
    }

    /** The same for the link under it. */
    private static int linkSize(Data d, boolean phone) {
        if (!hasCode(d)) return 15;
        return Math.max(11, Math.min(15, (int) ((phone ? 290 : 480) / (shownUrl(d).length() * 0.54))));
    }

    private static String name(Data d) {
        return d.name() == null || d.name().isBlank() ? "there" : d.name().trim();
    }

    private static String joinUrl(Data d) {
        return trimSlash(d.appBaseUrl()) + "/join/" + enc(d.inviteCode().trim());
    }

    private static String shownUrl(Data d) {
        return joinUrl(d).replaceFirst("^https?://", "").replaceFirst("^www\\.", "");
    }

    private static String link(Data d, String path) {
        return trimSlash(d.appBaseUrl()) + path + UTM;
    }

    /** No "Manage emails" here: sign-in is closed until launch. */
    private static List<String[]> links(Data d) {
        List<String[]> l = new ArrayList<>();
        l.add(new String[]{"unismusic.com", link(d, "/")});
        l.add(new String[]{"Unsubscribe", d.unsubscribeUrl()});
        return l;
    }

    private static String date(LocalDate day, String pattern) {
        return day.format(DateTimeFormatter.ofPattern(pattern, Locale.US));
    }

    /** For links: spaces as %20, since mail apps show a "+" as a plus. */
    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static EmailTheme th(Data d) {
        return EmailTheme.of(d.theme());
    }

    // ── Plain-text part ───────────────────────────────────────────────────────

    private static String plainText(Data d) {
        StringBuilder t = new StringBuilder();
        t.append("HARLEM DECIDES WHAT PLAYS NEXT\n")
         .append("Unis opens ").append(openingDay(d)).append(": ").append(date(d.launchDate(), "EEEE, MMMM d")).append("\n\n")
         .append(opening(d)).append("\n\n").append(ask(d)).append("\n\n");
        if (hasCode(d)) {
            t.append("Your invite code: ").append(d.inviteCode().trim()).append("\n").append(joinUrl(d)).append("\n")
             .append(joinedLine(d)).append("\n\n")
             .append("Send it to five people today. Copy this:\n\n")
             .append(shareMessage(d)).append(" ").append(joinUrl(d)).append("\n\n")
             .append("When they listen, you earn. Every month, Unis shares part of what it takes in, based on listening. ")
             .append("Part of the share is yours: 10% from each person you invite, 5% from each person they invite, and 2% one step after that. ")
             .append(SHARE_TERMS).append("\n\n");
        }
        t.append("See you ").append(weekday(d)).append(". We’ll email you when the doors open.\n\n")
         .append(EmailBrand.footerText(why(), links(d), d.postalAddress()));
        return t.toString();
    }
}
