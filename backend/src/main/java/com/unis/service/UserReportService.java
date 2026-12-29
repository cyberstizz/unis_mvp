package com.unis.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * Members reporting members: filing a report, and the staff queue that works
 * through them (admin -> Moderation -> Reports). Table: user_reports
 * (sql/V2026_12q__user_reports.sql).
 *
 * A report carries the last few messages the reported person sent the
 * reporter, up to when it was made, so staff can see what it's about. Nothing
 * the reporter wrote is shown, and no other chats.
 */
@Service
public class UserReportService {

    private static final Logger log = LoggerFactory.getLogger(UserReportService.class);
    private static final int MESSAGES_SHOWN = 5;
    private static final int MAX_TEXT = 500;

    private final JdbcTemplate jdbc;
    private final ModerationService moderationService;

    public UserReportService(JdbcTemplate jdbc, ModerationService moderationService) {
        this.jdbc = jdbc;
        this.moderationService = moderationService;
    }

    /** Files a report. The same open report twice (a double tap) counts once. */
    @Transactional
    public void file(UUID reporterId, UUID reportedUserId, String reason) {
        if (reporterId.equals(reportedUserId)) throw new RuntimeException("You can't report yourself.");
        String why = clip(reason);
        int added = jdbc.update("""
                INSERT INTO user_reports (reporter_id, reported_user_id, reason)
                SELECT ?, ?, ?
                 WHERE NOT EXISTS (
                       SELECT 1 FROM user_reports
                        WHERE reporter_id = ? AND reported_user_id = ? AND status = 'open'
                          AND COALESCE(reason, '') = COALESCE(CAST(? AS text), ''))
                """, reporterId, reportedUserId, why, reporterId, reportedUserId, why);
        log.info("[Report] action=file status={} reporter={} reported={}", added == 0 ? "duplicate" : "ok",
                reporterId, reportedUserId);
    }

    /** One page of reports, open ones oldest first (longest wait on top), handled ones newest first. */
    public Map<String, Object> list(String status, int page, int size) {
        boolean open = !"handled".equals(status);
        int limit = Math.max(1, Math.min(size, 50));
        List<Map<String, Object>> rows = jdbc.query("""
                SELECT r.report_id, r.reason, r.status, r.note, r.created_at, r.handled_at,
                       r.reporter_id, COALESCE(NULLIF(a.display_name, ''), a.username) AS reporter_name,
                       r.reported_user_id, COALESCE(NULLIF(b.display_name, ''), b.username) AS reported_name,
                       b.deleted_at IS NOT NULL AS reported_deleted,
                       COALESCE(NULLIF(h.display_name, ''), h.username) AS handler_name,
                       (SELECT COUNT(*) FROM user_reports x WHERE x.reported_user_id = r.reported_user_id) AS total_against
                  FROM user_reports r
                  JOIN users a ON a.user_id = r.reporter_id
                  JOIN users b ON b.user_id = r.reported_user_id
                  LEFT JOIN users h ON h.user_id = r.handled_by
                 WHERE r.status = ?
                 ORDER BY\s""" + (open ? "r.created_at ASC" : "r.handled_at DESC NULLS LAST") + " LIMIT ? OFFSET ?",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("reportId", rs.getObject("report_id", UUID.class));
                    m.put("reason", rs.getString("reason"));
                    m.put("status", rs.getString("status"));
                    m.put("note", rs.getString("note"));
                    m.put("createdAt", iso(rs.getTimestamp("created_at")));
                    m.put("handledAt", iso(rs.getTimestamp("handled_at")));
                    m.put("handledBy", rs.getString("handler_name"));
                    m.put("reporterId", rs.getObject("reporter_id", UUID.class));
                    m.put("reporterName", rs.getString("reporter_name"));
                    m.put("reportedUserId", rs.getObject("reported_user_id", UUID.class));
                    m.put("reportedName", rs.getString("reported_name"));
                    m.put("reportedDeleted", rs.getBoolean("reported_deleted"));
                    m.put("totalAgainst", rs.getInt("total_against"));
                    return m;
                }, open ? "open" : "handled", limit, Math.max(0, page) * limit);
        for (Map<String, Object> m : rows) m.put("messages", messages((UUID) m.get("reportId")));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("content", rows);
        body.put("openCount", count("open"));
        body.put("handledCount", count("handled"));
        return body;
    }

    /** Marks a report handled, or puts it back to open. Written to the audit log. */
    @Transactional
    public void setStatus(UUID reportId, UUID staffId, String status, String note) {
        if (!"open".equals(status) && !"handled".equals(status)) {
            throw new IllegalArgumentException("status must be open or handled");
        }
        boolean handled = "handled".equals(status);
        List<UUID> reported = jdbc.query("SELECT reported_user_id FROM user_reports WHERE report_id = ?",
                (rs, i) -> rs.getObject("reported_user_id", UUID.class), reportId);
        if (reported.isEmpty()) throw new NoSuchElementException("Report not found");
        if (handled) {
            jdbc.update("UPDATE user_reports SET status = 'handled', handled_by = ?, handled_at = NOW(), note = ? WHERE report_id = ?",
                    staffId, clip(note), reportId);
        } else {
            jdbc.update("UPDATE user_reports SET status = 'open', handled_by = NULL, handled_at = NULL WHERE report_id = ?", reportId);
        }
        moderationService.logAction(staffId, handled ? "report_handled" : "report_reopened", "user",
                reported.get(0), clip(note), "reportId=" + reportId);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** The reported person's last messages to the reporter, oldest first. */
    private List<Map<String, Object>> messages(UUID reportId) {
        return jdbc.query("""
                SELECT body, created_at FROM (
                    SELECT m.id, m.body, m.created_at
                      FROM user_reports r
                      JOIN conversations c
                        ON (c.participant_one = r.reporter_id AND c.participant_two = r.reported_user_id)
                        OR (c.participant_two = r.reporter_id AND c.participant_one = r.reported_user_id)
                      JOIN messages m ON m.conversation_id = c.id AND m.sender_id = r.reported_user_id
                     WHERE r.report_id = ? AND m.body IS NOT NULL AND m.body <> ''
                       AND m.created_at <= r.created_at
                     ORDER BY m.created_at DESC
                     LIMIT ?) last
                 ORDER BY created_at
                """, (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("body", rs.getString("body"));
                    m.put("createdAt", iso(rs.getTimestamp("created_at")));
                    return m;
                }, reportId, MESSAGES_SHOWN);
    }

    private int count(String status) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM user_reports WHERE status = ?", Integer.class, status);
        return n == null ? 0 : n;
    }

    private static String iso(Timestamp t) {
        return t == null ? null : t.toInstant().toString();
    }

    private static String clip(String s) {
        if (s == null || s.isBlank()) return null;
        String t = s.trim();
        return t.length() <= MAX_TEXT ? t : t.substring(0, MAX_TEXT);
    }
}
