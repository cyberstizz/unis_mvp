package com.unis.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

/**
 * Listening time for Your stats and Rewind: how many seconds a listener
 * actually heard a song, added up per New York day in listen_time.
 *
 * Kept apart on purpose. The web player's ListenMeter only watches the
 * player and sends one small report per song; nothing about plays, points,
 * races, payouts or Day ones reads this table, and a failed report changes
 * nothing but a stats number.
 *
 * Each report is capped at the song's length plus 20% (a slowed-down
 * beat-locked song runs a little long) and never more than 30 minutes, so a
 * stuck tab can't add hours.
 */
@Service
public class ListenTimeService {

    private static final Logger log = LoggerFactory.getLogger(ListenTimeService.class);

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final int MAX_REPORT_SECS = 30 * 60;
    private static final int FALLBACK_SONG_SECS = 10 * 60;

    private final JdbcTemplate jdbc;

    public ListenTimeService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Adds what was heard. Returns the seconds kept (0 when nothing was). */
    public int record(UUID userId, UUID songId, double seconds) {
        if (userId == null || songId == null || !(seconds >= 1)) return 0;

        List<Integer> durations = jdbc.queryForList(
            "SELECT duration FROM songs WHERE song_id = ? AND deleted_at IS NULL", Integer.class, songId);
        if (durations.isEmpty()) return 0;

        Integer durationMs = durations.get(0);
        int songSecs = durationMs != null && durationMs > 0 ? durationMs / 1000 : FALLBACK_SONG_SECS;
        int cap = Math.min(MAX_REPORT_SECS, (int) Math.ceil(songSecs * 1.2) + 5);
        int kept = (int) Math.min(Math.round(seconds), cap);
        if (kept <= 0) return 0;

        jdbc.update(
            "INSERT INTO listen_time (user_id, song_id, day, seconds, updated_at) VALUES (?, ?, ?, ?, NOW()) " +
            "ON CONFLICT (user_id, song_id, day) DO UPDATE SET " +
            "  seconds = listen_time.seconds + EXCLUDED.seconds, updated_at = NOW()",
            userId, songId, LocalDate.now(NY), kept);

        log.debug("[ListenTime] action=record user={} song={} secs={} sent={}", userId, songId, kept, seconds);
        return kept;
    }
}
