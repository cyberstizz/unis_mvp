package com.unis.service;

import com.unis.service.mail.EmailBrand;
import com.unis.service.mail.EmailLayout;
import com.unis.service.mail.EmailTheme;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Winner announcements.
 *
 *   - card(awardId): everything a share card needs (title, winner, period,
 *     photo, caption). Public: it backs the /award/:id page people share.
 *   - announcements(date): every card for awards whose period ended that day
 *     (Admin → Announcements), so Unis can post them.
 *   - notifyNewWinners(): emails each new winner (WinnerNoticeScheduler, a few
 *     minutes after RaceCloseScheduler closes races). awards.winner_notified_at
 *     marks who's been told; each award is claimed before sending, so it's
 *     emailed once even with two server instances.
 *
 * Photos follow the same rule as profile galleries: a winner under
 * ArtistPhotoService.PUBLIC_PHOTO_MIN_AGE is shown by name only.
 *
 * Captions state the award exactly ("Uptown Harlem's Rap Artist of the Day")
 * and never stronger claims like "the #1 rapper in Harlem".
 */
@Service
public class AwardCardService {

    private static final Logger log = LoggerFactory.getLogger(AwardCardService.class);
    private static final ZoneId HARLEM = ZoneId.of("America/New_York");

    private static final Map<String, String> UNIT = Map.of(
            "Daily", "Day", "Weekly", "Week", "Monthly", "Month",
            "Quarterly", "Quarter", "Midterm", "Half-Year", "Annual", "Year");

    private final JdbcTemplate jdbc;
    private final EmailService email;

    @Value("${app.frontend.url:https://unismusic.com}")
    private String frontendUrl;

    @Value("${unis.api-base-url:http://localhost:8080}")
    private String apiBaseUrl;

    @Value("${UNIS_WINNER_EMAIL_LIMIT:80}")
    private int emailLimitPerRun;

    public AwardCardService(JdbcTemplate jdbc, EmailService email) {
        this.jdbc = jdbc;
        this.email = email;
    }

    private static final String CARD_SQL =
            "SELECT a.award_id, a.target_type, a.award_date, g.name AS genre, j.name AS jurisdiction, " +
            "  vi.name AS interval_name, s.song_id, s.title AS song_title, s.artwork_url, " +
            "  u.user_id AS artist_id, u.username, u.display_name, u.photo_url, u.date_of_birth, u.email, " +
            "  u.email_notifications, u.unsubscribe_token, u.theme_preference, " +
            // Social drafts: the winner's "Announce my wins" setting, and what
            // the drafts job did with this award (SocialDraftService).
            "  u.announce_wins, a.social_status, a.social_error, a.social_handled_at, " +
            // ★ Foil (Dec 2026): which number this award is in its race, e.g. the
            //   48th Rap Song of the Week in Uptown Harlem → "№ 048" on the card.
            "  (SELECT COUNT(*) FROM awards a2 WHERE a2.target_type = a.target_type " +
            "     AND a2.jurisdiction_id = a.jurisdiction_id AND a2.interval_id = a.interval_id " +
            "     AND (a2.genre_id = a.genre_id OR (a2.genre_id IS NULL AND a.genre_id IS NULL)) " +
            "     AND a2.award_date <= a.award_date) AS edition " +
            "FROM awards a " +
            "JOIN jurisdictions j ON j.jurisdiction_id = a.jurisdiction_id " +
            "JOIN voting_intervals vi ON vi.interval_id = a.interval_id " +
            "LEFT JOIN genres g ON g.genre_id = a.genre_id " +
            "LEFT JOIN songs s ON a.target_type = 'song' AND s.song_id = a.target_id " +
            "JOIN users u ON u.user_id = CASE WHEN a.target_type = 'song' THEN s.artist_id ELSE a.target_id END " +
            "WHERE u.deleted_at IS NULL AND a.target_type IN ('artist', 'song') ";

    /** The share card for one award, or empty if it's gone (or the winner's account is). */
    public Optional<Map<String, Object>> card(UUID awardId) {
        List<Map<String, Object>> rows = jdbc.query(CARD_SQL + "AND a.award_id = ?", (rs, i) -> row(rs), awardId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(publicView(rows.get(0)));
    }

    /**
     * Every card for awards whose period ended on this day, biggest award first
     * (Admin → Announcements). Includes whether the winner allows announcing
     * and what the social drafts job did with each one.
     */
    public List<Map<String, Object>> announcements(LocalDate date) {
        return jdbc.query(CARD_SQL + "AND a.award_date = ? " + ORDER,
                (rs, i) -> adminView(row(rs)), date);
    }

    private static final String ORDER = "ORDER BY vi.duration_days DESC, j.depth NULLS FIRST, j.name, g.name NULLS FIRST, a.target_type";

    /** The admin view of these awards, in announcement order (SocialDraftService). */
    public List<Map<String, Object>> adminCards(Collection<UUID> awardIds) {
        if (awardIds == null || awardIds.isEmpty()) return List.of();
        String marks = String.join(",", Collections.nCopies(awardIds.size(), "?"));
        return jdbc.query(CARD_SQL + "AND a.award_id IN (" + marks + ") " + ORDER,
                (rs, i) -> adminView(row(rs)), awardIds.toArray());
    }

    /** Yesterday in Harlem: the day whose winners the morning posts announce. */
    public static LocalDate yesterday() {
        return LocalDate.now(HARLEM).minusDays(1);
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Winner emails (WinnerNoticeScheduler)
    // ═════════════════════════════════════════════════════════════════════════

    public int notifyNewWinners() {
        if (!email.isConfigured()) return 0;
        // Only recent awards, so a long outage can't send a pile of old news.
        List<UUID> pending = jdbc.query(
                // Someone who won a place overall also won their genre there: one
                // email, for the bigger win.
                "SELECT a.award_id FROM awards a WHERE a.winner_notified_at IS NULL " +
                "AND a.created_at >= NOW() - INTERVAL '3 days' " +
                "AND NOT (a.genre_id IS NOT NULL AND EXISTS (SELECT 1 FROM awards o WHERE o.genre_id IS NULL " +
                "  AND o.target_type = a.target_type AND o.target_id = a.target_id " +
                "  AND o.jurisdiction_id = a.jurisdiction_id AND o.interval_id = a.interval_id " +
                "  AND o.award_date = a.award_date)) " +
                "ORDER BY a.created_at LIMIT ?",
                (rs, i) -> rs.getObject(1, UUID.class), Math.max(1, emailLimitPerRun));
        int sent = 0, skipped = 0, failed = 0;
        for (UUID id : pending) {
            int claimed = jdbc.update(
                    "UPDATE awards SET winner_notified_at = NOW() WHERE award_id = ? AND winner_notified_at IS NULL", id);
            if (claimed == 0) continue;
            List<Map<String, Object>> rows = jdbc.query(CARD_SQL + "AND a.award_id = ?", (rs, i) -> row(rs), id);
            if (rows.isEmpty()) { skipped++; continue; }
            Map<String, Object> r = rows.get(0);
            if (!Boolean.TRUE.equals(r.get("emailNotifications")) || r.get("email") == null) { skipped++; continue; }
            if (sendWinnerEmail(r)) {
                sent++;
            } else {
                failed++;
                // Let the next run try again (it stops after 3 days).
                jdbc.update("UPDATE awards SET winner_notified_at = NULL WHERE award_id = ?", id);
            }
        }
        if (!pending.isEmpty()) {
            log.info("[WinnerEmail] action=run awards={} sent={} skipped={} failed={}", pending.size(), sent, skipped, failed);
        }
        return sent;
    }

    private boolean sendWinnerEmail(Map<String, Object> r) {
        String title = (String) r.get("title");
        String name = (String) r.get("username");
        boolean song = "song".equals(r.get("targetType"));
        String subject = song
                ? "“" + r.get("songTitle") + "” is " + title
                : "You're " + title;
        String pageUrl = base() + "/award/" + r.get("awardId");
        Object token = r.get("unsubscribeToken");
        String unsubscribeUrl = token == null ? null : apiBaseUrl + "/api/v1/users/unsubscribe?token=" + token;
        String period = String.valueOf(r.get("periodLabel"));
        String picture = absolute(song ? (String) r.get("artworkUrl") : (String) r.get("photoUrl"));

        List<String[]> links = new ArrayList<>();
        links.add(new String[]{"Manage emails", base() + "/artistDashboard#settings"});
        if (unsubscribeUrl != null) links.add(new String[]{"Unsubscribe", unsubscribeUrl});

        EmailLayout.Rendered mail = EmailLayout.start(base(), EmailTheme.of((String) r.get("theme")), subject,
                        "Your award card is ready. Post it so your fans see it.", "You won")
                .badge("★", EmailBrand.GOLD, "#2a2208", true)
                .label(title, EmailBrand.GOLD, true)
                .intro(null, song ? "“" + r.get("songTitle") + "” won, " + name + "." : "You won, " + name + ".",
                        r.get("jurisdiction") + "’s votes, plays and likes decided it, for " + period + ".", true)
                .raw(awardCard(title, song ? (String) r.get("songTitle") : name, period, picture), null)
                .button("Open your award page", pageUrl)
                .note("Your award page has a card made for Instagram and TikTok. Post it so your fans see it.")
                .footer("You got this because you won an award on Unis.", links, null);
        Map<String, String> headers = unsubscribeUrl == null ? null : Map.of(
                "List-Unsubscribe", "<" + unsubscribeUrl + ">",
                "List-Unsubscribe-Post", "List-Unsubscribe=One-Click");
        return email.send((String) r.get("email"), mail.subject(), mail.html(), mail.text(), headers, "winner");
    }

    /** The award, gold-edged: the winner's photo (or the song's artwork) when there is one, the title, the period. */
    private static String awardCard(String title, String who, String period, String picture) {
        StringBuilder h = new StringBuilder(1500);
        h.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" bgcolor=\"#14120a\" ")
         .append("style=\"background-color:#14120a;border:1px solid #4a3c14;border-radius:20px;\"><tr><td align=\"center\" style=\"padding:26px 20px;\">");
        if (picture != null) {
            h.append("<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" align=\"center\" style=\"margin:0 auto 16px;\"><tr>")
             .append("<td width=\"120\" height=\"120\" background=\"").append(EmailBrand.attr(picture))
             .append("\" style=\"width:120px;height:120px;border-radius:999px;border:3px solid ").append(EmailBrand.GOLD)
             .append(";background-color:#1b1a12;background-image:url('").append(EmailBrand.cssUrl(picture))
             .append("');background-size:cover;background-position:center;font-size:0;line-height:0;\">&nbsp;</td></tr></table>");
        }
        h.append("<p style=\"margin:0 0 6px;").append(EmailBrand.font(12, 700, EmailBrand.GOLD))
         .append("letter-spacing:0.08em;text-transform:uppercase;\">").append(EmailBrand.esc(title)).append("</p>")
         .append("<p style=\"margin:0 0 6px;").append(EmailBrand.font(24, 800, EmailBrand.INK)).append("line-height:30px;letter-spacing:-0.02em;\">")
         .append(EmailBrand.esc(who)).append("</p>")
         .append("<p style=\"margin:0;").append(EmailBrand.font(13, 400, "#a89a6a")).append("\">").append(EmailBrand.esc(period)).append("</p>")
         .append("</td></tr></table>");
        return h.toString();
    }

    /** Only links a mail app can load; stored paths without a host are left out. */
    private static String absolute(String url) {
        return url != null && url.matches("(?i)^https://.+") ? url : null;
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Helpers
    // ═════════════════════════════════════════════════════════════════════════

    private Map<String, Object> row(ResultSet rs) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        UUID awardId = rs.getObject("award_id", UUID.class);
        String interval = rs.getString("interval_name");
        String targetType = rs.getString("target_type");
        String genre = capitalize(rs.getString("genre"));
        String jurisdiction = rs.getString("jurisdiction");
        LocalDate awardDate = rs.getObject("award_date", LocalDate.class);
        LocalDate dob = rs.getObject("date_of_birth", LocalDate.class);
        boolean minor = dob != null && Period.between(dob, LocalDate.now(HARLEM)).getYears() < ArtistPhotoService.PUBLIC_PHOTO_MIN_AGE;
        String unit = UNIT.getOrDefault(interval, "Day");
        String kind = "song".equals(targetType) ? "Song" : "Artist";
        String title = jurisdiction + ("Unis".equals(jurisdiction) ? " " : "'s ") + (genre.isEmpty() ? "" : genre + " ") + kind + " of the " + unit;

        m.put("awardId", awardId);
        m.put("edition", rs.getLong("edition"));
        m.put("targetType", targetType);
        m.put("interval", interval);
        m.put("unit", unit);
        m.put("genre", genre);
        m.put("jurisdiction", jurisdiction);
        m.put("awardDate", awardDate == null ? null : awardDate.toString());
        m.put("periodLabel", periodLabel(interval, awardDate));
        m.put("title", title);
        m.put("artistId", rs.getObject("artist_id", UUID.class));
        // "username" is the name the card, page, winner email and social post
        // show: the artist name when set. "handle" is the @username.
        String displayName = rs.getString("display_name");
        m.put("username", displayName != null && !displayName.isBlank() ? displayName.trim() : rs.getString("username"));
        m.put("handle", rs.getString("username"));
        m.put("songId", rs.getObject("song_id", UUID.class));
        m.put("songTitle", rs.getString("song_title"));
        m.put("photoUrl", minor ? null : rs.getString("photo_url"));
        m.put("artworkUrl", rs.getString("artwork_url"));
        // Private fields, used only for the winner email.
        m.put("email", rs.getString("email"));
        m.put("emailNotifications", rs.getObject("email_notifications"));
        m.put("unsubscribeToken", rs.getObject("unsubscribe_token"));
        m.put("theme", rs.getString("theme_preference"));
        // Admin-only fields (adminView keeps them, publicView drops them).
        Object announce = rs.getObject("announce_wins");
        m.put("announceWins", announce == null || Boolean.TRUE.equals(announce));
        m.put("socialStatus", rs.getString("social_status"));
        m.put("socialError", rs.getString("social_error"));
        Object handled = rs.getObject("social_handled_at");
        m.put("socialHandledAt", handled == null ? null : handled.toString());
        return m;
    }

    /** What anyone may see: drops the email fields and adds the share link and caption. */
    private Map<String, Object> publicView(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>(r);
        m.remove("email");
        m.remove("emailNotifications");
        m.remove("unsubscribeToken");
        m.remove("theme");
        m.remove("announceWins");
        m.remove("socialStatus");
        m.remove("socialError");
        m.remove("socialHandledAt");
        String pageUrl = base() + "/award/" + r.get("awardId");
        m.put("pageUrl", pageUrl);
        m.put("caption", caption(r, pageUrl));
        return m;
    }

    /** The public view plus the admin-only fields: the announce setting and the social drafts status. */
    private Map<String, Object> adminView(Map<String, Object> r) {
        Map<String, Object> m = publicView(r);
        m.put("announceWins", r.get("announceWins"));
        m.put("socialStatus", r.get("socialStatus"));
        m.put("socialError", r.get("socialError"));
        m.put("socialHandledAt", r.get("socialHandledAt"));
        return m;
    }

    private static String caption(Map<String, Object> r, String pageUrl) {
        String jurisdiction = (String) r.get("jurisdiction");
        String winner = "song".equals(r.get("targetType"))
                ? "“" + r.get("songTitle") + "” by " + r.get("username")
                : String.valueOf(r.get("username"));
        return r.get("title") + ": " + winner + ". " + jurisdiction + "'s votes, plays and likes decided it. "
                + "Congrats for representing " + jurisdiction + ".\n\nHear it on Unis: " + pageUrl;
    }

    /** "the week of Nov 23, 2026", "November 2026"… Public for the artist page's trophy case. */
    public static String periodLabel(String interval, LocalDate end) {
        if (end == null) return "";
        LocalDate[] p = RaceClockService.periodContaining(interval, end);
        DateTimeFormatter md = DateTimeFormatter.ofPattern("MMM d", Locale.US);
        return switch (interval == null ? "" : interval) {
            case "Weekly" -> "the week of " + md.format(p[0]) + ", " + p[0].getYear();
            case "Monthly" -> DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US).format(p[0]);
            case "Quarterly" -> "Q" + ((p[0].getMonthValue() - 1) / 3 + 1) + " " + p[0].getYear();
            case "Midterm" -> (p[0].getMonthValue() == 1 ? "January to June " : "July to December ") + p[0].getYear();
            case "Annual" -> String.valueOf(p[0].getYear());
            default -> DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.US).format(end);
        };
    }

    private static String capitalize(String s) {
        if (s == null || s.isBlank()) return "";
        String t = s.trim();
        return t.substring(0, 1).toUpperCase(Locale.US) + t.substring(1);
    }

    private String base() {
        return frontendUrl.endsWith("/") ? frontendUrl.substring(0, frontendUrl.length() - 1) : frontendUrl;
    }
}
