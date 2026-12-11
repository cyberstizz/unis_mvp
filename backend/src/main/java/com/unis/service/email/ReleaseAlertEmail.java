package com.unis.service.email;

import com.unis.service.ReleaseAlertService.Item;
import com.unis.service.mail.EmailBrand;
import com.unis.service.mail.EmailTheme;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static com.unis.service.mail.EmailBrand.*;

/**
 * The daily release email: "New music from artists you follow".
 *
 * <p>Same rules as the Sunday email: table layout, inline styles, a 600px
 * column, covers drawn as cell backgrounds (Gmail ignores object-fit), a
 * plain-text part, a hidden preheader, and the Unis logo from EmailBrand.
 * Pure Java, no Spring.
 */
public final class ReleaseAlertEmail {

    public record Rendered(String subject, String html, String text) {}

    private static final int MAX_ITEMS = 8;
    private static final String UTM = "utm_source=unis_alerts&utm_medium=email&utm_campaign=release_alert";

    private ReleaseAlertEmail() {}

    public static Rendered render(String appBaseUrl, Function<String, String> media, List<Item> items,
                                  String unsubscribeUrl, String manageUrl, String postalAddress, String theme) {
        String app = appBaseUrl == null ? "" : appBaseUrl.replaceAll("/+$", "");
        EmailTheme t = EmailTheme.of(theme);
        String subject = subject(items);
        Item first = items.get(0);
        String preheader = items.size() == 1
            ? first.artistName() + " " + verb(first) + ": " + first.title() + ". Play it first."
            : first.artistName() + " " + verb(first) + ": " + first.title() + ", plus " + (items.size() - 1)
                + (items.size() == 2 ? " more." : " more from artists you follow.");
        String heading = items.size() == 1
            ? first.artistName() + " " + verb(first) + "."
            : "New music from artists you follow.";

        StringBuilder h = new StringBuilder(12_000);
        EmailBrand.open(h, subject, preheader, ".cover{height:340px!important;}");
        EmailBrand.header(h, app, link(app, "/"), "New releases", t);

        h.append("<tr><td class=\"px\" style=\"padding:0 24px 22px;\">")
         .append(kicker("Out now", t, app))
         .append("<h1 class=\"h1\" style=\"margin:0;").append(font(32, 800, INK)).append("line-height:38px;letter-spacing:-0.03em;\">")
         .append(esc(heading)).append("</h1></td></tr>");

        feature(h, app, media, first, t);

        int shown = 1;
        for (int i = 1; i < items.size() && shown < MAX_ITEMS; i++, shown++) {
            row(h, app, media, items.get(i), t);
        }
        if (items.size() > shown) {
            int more = items.size() - shown;
            h.append("<tr><td class=\"px\" style=\"padding:14px 24px 0;").append(font(14, 600, t.ink())).append("\">")
             .append("<a href=\"").append(attr(link(app, "/messages"))).append("\" style=\"color:").append(t.ink()).append(";\">")
             .append("And ").append(more).append(" more in Unis &rarr;</a></td></tr>");
        }

        List<String[]> links = List.<String[]>of(new String[]{"Manage release alerts", manageUrl}, new String[]{"Unsubscribe", unsubscribeUrl});
        String why = "You got this because you follow these artists on Unis. You get at most one of these a day, "
            + "and only when there’s something new.";
        EmailBrand.footer(h, why, links, postalAddress);
        EmailBrand.close(h);

        StringBuilder tx = new StringBuilder(1024);
        tx.append(heading).append("\n\n");
        int n = 0;
        for (Item it : items) {
            if (n++ >= MAX_ITEMS) break;
            tx.append(it.artistName()).append(" ").append(verb(it)).append(": ").append(it.title()).append("\n");
            if (it.note() != null && !it.note().isBlank()) tx.append("“").append(it.note()).append("”\n");
            tx.append(itemLink(app, it)).append("\n\n");
        }
        tx.append(EmailBrand.footerText(why, links, postalAddress));

        return new Rendered(subject, h.toString(), tx.toString());
    }

    /** The newest release, big: its cover, who and what, the artist's note, and "Play it first". */
    private static void feature(StringBuilder h, String app, Function<String, String> media, Item it, EmailTheme t) {
        String href = itemLink(app, it);
        String cover = it.coverUrl() == null ? null : media.apply(it.coverUrl());
        h.append("<tr><td class=\"px\" style=\"padding:0 24px 8px;\">")
         .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" bgcolor=\"").append(CARD)
         .append("\" style=\"background-color:").append(CARD).append(";border:1px solid ").append(LINE).append(";border-radius:22px;\">")
         .append("<tr><td class=\"cover\" height=\"420\" ");
        // The cover as a cell background (cover crop, since Gmail ignores object-fit); the HTML attribute covers older apps.
        if (cover != null) {
            h.append("background=\"").append(attr(cover)).append("\" style=\"height:420px;border-radius:22px 22px 0 0;background-color:")
             .append(t.tint()).append(";background-image:url('").append(cssUrl(cover))
             .append("');background-size:cover;background-position:center;\">");
        } else {
            h.append("align=\"center\" valign=\"middle\" style=\"height:420px;border-radius:22px 22px 0 0;background-color:").append(t.tint())
             .append(";").append(font(120, 800, t.tintInk())).append("\">").append(esc(initial(it.title())));
        }
        h.append("<a href=\"").append(attr(href)).append("\" style=\"display:block;height:100%;text-decoration:none;\">&nbsp;</a></td></tr>")
         .append("<tr><td style=\"padding:20px 22px 22px;\">")
         .append("<p style=\"margin:0 0 4px;").append(font(13, 600, t.ink())).append("\">")
         .append(esc(it.artistName())).append(" &middot; ").append(esc(kindLabel(it))).append("</p>")
         .append("<p style=\"margin:0 0 ").append(it.note() != null && !it.note().isBlank() ? "8" : "16").append("px;")
         .append(font(26, 800, INK)).append("line-height:32px;letter-spacing:-0.02em;\">")
         .append("<a href=\"").append(attr(href)).append("\" style=\"color:").append(INK).append(";\">").append(esc(it.title())).append("</a></p>");
        if (it.note() != null && !it.note().isBlank()) {
            h.append("<p style=\"margin:0 0 16px;").append(font(14, 400, INK_2)).append("line-height:21px;font-style:italic;\">“")
             .append(esc(it.note())).append("”</p>");
        }
        // Outlook's width: the column less the card's border and padding.
        h.append(button(href, "▶  Play it first", t, true, COLUMN_INNER - 2 - 44))
         .append("</td></tr></table></td></tr>");
    }

    /** Every other release: small cover, who, what, and a play button. */
    private static void row(StringBuilder h, String app, Function<String, String> media, Item it, EmailTheme t) {
        String href = itemLink(app, it);
        String cover = it.coverUrl() == null ? null : media.apply(it.coverUrl());
        h.append("<tr><td class=\"px\" style=\"padding:0 24px;\">")
         .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"border-bottom:1px solid ")
         .append(LINE).append(";\"><tr>")
         .append("<td width=\"76\" style=\"width:76px;padding:14px 0;vertical-align:middle;\">")
         .append("<a href=\"").append(attr(href)).append("\" style=\"display:block;width:64px;height:64px;border-radius:10px;");
        if (cover != null) {
            h.append("background:").append(t.tint()).append(" url('").append(cssUrl(cover)).append("') center/cover no-repeat;");
        } else {
            h.append("background:").append(t.tint()).append(";");
        }
        h.append("\">&nbsp;</a></td>")
         .append("<td style=\"padding:14px 12px 14px 0;vertical-align:middle;\">")
         .append("<p style=\"margin:0 0 2px;").append(font(16, 700, INK)).append("line-height:21px;\">")
         .append("<a href=\"").append(attr(href)).append("\" style=\"color:").append(INK).append(";\">").append(esc(it.title())).append("</a></p>")
         .append("<p style=\"margin:0;").append(font(13, 400, MUTED)).append("line-height:18px;\">")
         .append(esc(it.artistName())).append(" &middot; ").append(esc(kindLabel(it))).append("</p></td>")
         .append("<td width=\"46\" align=\"right\" style=\"width:46px;vertical-align:middle;\">")
         .append("<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>")
         .append("<td width=\"44\" height=\"44\" align=\"center\" valign=\"middle\" style=\"width:44px;height:44px;border:1px solid #3a4157;border-radius:999px;\">")
         .append("<a href=\"").append(attr(href)).append("\" style=\"display:block;").append(font(14, 700, INK)).append("line-height:44px;text-decoration:none;\" aria-label=\"Play ")
         .append(esc(it.title())).append("\">&#9654;</a></td></tr></table></td>")
         .append("</tr></table></td></tr>");
    }

    /** "Single", "EP + a new song", "New song", "2 new songs". */
    private static String kindLabel(Item it) {
        if ("RELEASE".equals(it.kind())) {
            String type = it.releaseType() == null ? "" : it.releaseType();
            String what = switch (type) {
                case "ALBUM" -> "Album";
                case "EP" -> "EP";
                case "MIXTAPE" -> "Mixtape";
                default -> "Single";
            };
            if (it.songCount() == 1) return what + " + a new song";
            return it.songCount() > 1 ? what + " + " + it.songCount() + " new songs" : what;
        }
        return it.songCount() > 1 ? it.songCount() + " new songs" : "New song";
    }

    private static String initial(String name) {
        String n = name == null ? "" : name.trim();
        return n.isEmpty() ? "?" : n.substring(0, n.offsetByCodePoints(0, 1)).toUpperCase(java.util.Locale.US);
    }

    /** "New from Nia Brooks", "New from Nia Brooks and Kay Monroe", "New from Nia Brooks, Kay Monroe and 2 others". */
    static String subject(List<Item> items) {
        Set<String> names = new LinkedHashSet<>();
        for (Item it : items) names.add(it.artistName());
        List<String> list = new ArrayList<>(names);
        if (list.size() == 1) return "New from " + list.get(0);
        if (list.size() == 2) return "New from " + list.get(0) + " and " + list.get(1);
        int others = list.size() - 2;
        return "New from " + list.get(0) + ", " + list.get(1) + " and " + others + (others == 1 ? " other" : " others");
    }

    /** "dropped an EP", "dropped a new song", "dropped 2 new songs", "dropped an album and a new song". */
    public static String verb(Item it) {
        if ("RELEASE".equals(it.kind())) {
            String type = it.releaseType() == null ? "" : it.releaseType();
            String what = switch (type) {
                case "ALBUM" -> "an album";
                case "EP" -> "an EP";
                case "MIXTAPE" -> "a mixtape";
                default -> "a single";
            };
            if (it.songCount() == 1) return "dropped " + what + " and a new song";
            if (it.songCount() > 1) return "dropped " + what + " and " + it.songCount() + " new songs";
            return "dropped " + what;
        }
        return it.songCount() > 1 ? "dropped " + it.songCount() + " new songs" : "dropped a new song";
    }

    private static String itemLink(String app, Item it) {
        UUID id = "RELEASE".equals(it.kind()) ? it.releaseId() : it.songId();
        String path = "RELEASE".equals(it.kind()) ? "/release/" + id : "/song/" + id;
        return link(app, path);
    }

    private static String link(String app, String path) {
        return app + path + (path.contains("?") ? "&" : "?") + UTM;
    }
}
