package com.unis.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Date;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Day ones: the First fans and Top fans on every song page.
 *
 *   First fans  the first ten people whose listen counted (a song_plays row:
 *               30 s of listening, see the player) in order of their first play.
 *   Top fans    the ten who played it most. At most DAILY_CAP plays a day
 *               (New York's day) count, so looping all day can't buy #1.
 *               Ties go to whoever found the song first.
 *
 * Who can appear (ELIGIBLE): adults (18+) with a public profile and the
 * "Show me on fan lists" switch on, not deleted, suspended or kept out of
 * metrics; never the song's artist, their accepted team, anyone the artist
 * has blocked, or anyone hidden from this song (fan_list_hides).
 *
 * Play counts never leave this class: only ranks, names and the day each
 * fan found the song. Worked out on request from song_plays (one index scan
 * per song, idx_song_plays_song_user), nothing stored per list.
 *
 * "Called it": a First fan who heard the song on or before the day of its
 * first award (a song race it won).
 */
@Service
public class DayOnesService {

    private static final Logger log = LoggerFactory.getLogger(DayOnesService.class);

    public static final int LIST_SIZE = 10;
    public static final int DAILY_CAP = 10;
    private static final String NY = "America/New_York";

    private final JdbcTemplate jdbc;

    public DayOnesService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // A play's New York date. played_at is stored in the server's zone
    // (LocalDateTime.now()), same handling as CommunityShareService.
    private static final String PLAY_DAY =
        "CAST((sp.played_at AT TIME ZONE CAST(? AS text)) AT TIME ZONE '" + NY + "' AS date)";

    // u = the listener. Params, in order: artistId, artistId, artistId, songId.
    private static final String ELIGIBLE = """
            u.deleted_at IS NULL
            AND COALESCE(u.public_profile, TRUE)
            AND COALESCE(u.show_on_fan_lists, TRUE)
            AND NOT COALESCE(u.exclude_from_metrics, FALSE)
            AND u.date_of_birth IS NOT NULL
            AND u.date_of_birth <= CURRENT_DATE - INTERVAL '18 years'
            AND u.user_id <> ?
            AND NOT EXISTS (SELECT 1 FROM artist_team_members t
                            WHERE t.artist_id = ? AND t.member_id = u.user_id AND t.status = 'ACCEPTED')
            AND NOT EXISTS (SELECT 1 FROM user_blocks b
                            WHERE b.blocker_id = ? AND b.blocked_id = u.user_id)
            AND NOT EXISTS (SELECT 1 FROM fan_list_hides h
                            WHERE h.song_id = ? AND h.user_id = u.user_id)
            AND NOT EXISTS (SELECT 1 FROM account_suspensions s
                            WHERE s.user_id = u.user_id AND s.lifted_at IS NULL
                              AND (s.expires_at IS NULL OR s.expires_at > NOW()))
            """;

    // Each listener's first play and capped play total. Params: zone, songId.
    private static final String FANS_CTE = """
            WITH daily AS (
                SELECT sp.user_id, %s AS d, LEAST(COUNT(*), %d) AS c, MIN(sp.played_at) AS first_at
                FROM song_plays sp
                WHERE sp.song_id = ? AND sp.user_id IS NOT NULL
                GROUP BY sp.user_id, d
            ),
            fans AS (
                SELECT user_id, SUM(c) AS score, MIN(first_at) AS first_at, MIN(d) AS first_day
                FROM daily GROUP BY user_id
            )
            """.formatted(PLAY_DAY, DAILY_CAP);

    private static final String FIRST_ORDER = "f.first_at ASC, f.user_id ASC";
    private static final String TOP_ORDER = "f.score DESC, f.first_at ASC, f.user_id ASC";

    /** The song as these lists need it, or 404 for a missing or removed song. */
    private record SongInfo(UUID songId, UUID artistId, LocalDate releaseDay) {}

    private SongInfo song(UUID songId) {
        List<SongInfo> rows = jdbc.query(
            "SELECT song_id, artist_id, " +
            "       CAST((created_at AT TIME ZONE CAST(? AS text)) AT TIME ZONE '" + NY + "' AS date) AS release_day " +
            "FROM songs WHERE song_id = ? AND deleted_at IS NULL",
            (rs, i) -> new SongInfo(
                (UUID) rs.getObject("song_id"),
                (UUID) rs.getObject("artist_id"),
                rs.getDate("release_day") != null ? rs.getDate("release_day").toLocalDate() : null),
            zone(), songId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That song isn't on Unis anymore.");
        return rows.get(0);
    }

    private static String zone() {
        return ZoneId.systemDefault().getId();
    }

    private Object[] eligibleParams(SongInfo s) {
        return new Object[] { s.artistId(), s.artistId(), s.artistId(), s.songId() };
    }

    private static Object[] concat(Object[]... parts) {
        List<Object> all = new ArrayList<>();
        for (Object[] p : parts) all.addAll(List.of(p));
        return all.toArray();
    }

    /** The top ten of one list, ranked 1..10. */
    private List<Map<String, Object>> list(SongInfo s, String order) {
        String sql = FANS_CTE +
            "SELECT f.user_id, f.first_day, u.username, u.photo_url, j.name AS area " +
            "FROM fans f " +
            "JOIN users u ON u.user_id = f.user_id " +
            "LEFT JOIN jurisdictions j ON j.jurisdiction_id = u.jurisdiction_id " +
            "WHERE " + ELIGIBLE +
            "ORDER BY " + order + " LIMIT " + LIST_SIZE;
        List<Map<String, Object>> rows = jdbc.queryForList(sql,
            concat(new Object[] { zone(), s.songId() }, eligibleParams(s)));
        List<Map<String, Object>> out = new ArrayList<>();
        int rank = 1;
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("rank", rank++);
            m.put("userId", r.get("user_id"));
            m.put("username", r.get("username"));
            m.put("photoUrl", r.get("photo_url"));
            m.put("area", r.get("area"));
            m.put("day", dayNumber(s, r.get("first_day")));
            out.add(m);
        }
        return out;
    }

    /** 1 for the day the song came out, 2 for the next, and so on. */
    private static Integer dayNumber(SongInfo s, Object firstDay) {
        if (s.releaseDay() == null || !(firstDay instanceof Date d)) return null;
        long days = d.toLocalDate().toEpochDay() - s.releaseDay().toEpochDay();
        return (int) Math.max(1, days + 1);
    }

    /** The viewer's place in one list, or null when they aren't on it. */
    private Integer rankOf(SongInfo s, String order, UUID userId) {
        String sql = FANS_CTE +
            "SELECT rnk FROM (" +
            "  SELECT f.user_id, ROW_NUMBER() OVER (ORDER BY " + order + ") AS rnk " +
            "  FROM fans f JOIN users u ON u.user_id = f.user_id " +
            "  WHERE " + ELIGIBLE +
            ") ranked WHERE user_id = ?";
        List<Integer> r = jdbc.queryForList(sql, Integer.class,
            concat(new Object[] { zone(), s.songId() }, eligibleParams(s), new Object[] { userId }));
        return r.isEmpty() ? null : r.get(0);
    }

    /** The song's first award, for "Called it": its day and where it won. */
    private Map<String, Object> firstWin(UUID songId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT a.award_date, j.name AS place, vi.name AS interval_name " +
            "FROM awards a " +
            "LEFT JOIN jurisdictions j ON j.jurisdiction_id = a.jurisdiction_id " +
            "LEFT JOIN voting_intervals vi ON vi.interval_id = a.interval_id " +
            "WHERE a.target_type = 'song' AND a.target_id = ? " +
            "ORDER BY a.award_date ASC LIMIT 1",
            songId);
        if (rows.isEmpty()) return null;
        Map<String, Object> r = rows.get(0);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("date", String.valueOf(r.get("award_date")));
        m.put("place", r.get("place"));
        m.put("interval", r.get("interval_name"));
        return m;
    }

    /**
     * Both lists plus, for a signed-in viewer, where they stand. viewerId may
     * be null (signed out). isAdmin lets staff use the artist's remove control.
     */
    public Map<String, Object> get(UUID songId, UUID viewerId, boolean isAdmin) {
        long started = System.nanoTime();
        SongInfo s = song(songId);

        List<Map<String, Object>> first = list(s, FIRST_ORDER);
        List<Map<String, Object>> top = list(s, TOP_ORDER);

        Map<String, Object> win = firstWin(songId);
        if (win != null) {
            LocalDate wonOn = LocalDate.parse((String) win.get("date"));
            for (Map<String, Object> f : first) {
                Integer day = (Integer) f.get("day");
                f.put("calledIt", day != null && s.releaseDay() != null
                    && !s.releaseDay().plusDays(day - 1L).isAfter(wonOn));
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("songId", s.songId());
        out.put("first", first);
        out.put("top", top);
        out.put("spotsLeft", Math.max(0, LIST_SIZE - first.size()));
        out.put("firstWin", win);
        out.put("canManage", viewerId != null && (isAdmin || viewerId.equals(s.artistId())));
        out.put("me", viewerId == null ? null : me(s, viewerId));

        log.debug("[DayOnes] action=get song={} first={} top={} ms={}", songId, first.size(), top.size(),
            (System.nanoTime() - started) / 1_000_000);
        return out;
    }

    /**
     * Where the viewer stands, private to them:
     *   listed   firstRank and topRank, their place among everyone who
     *            qualifies (past 10 means they're not on the public list yet)
     *   artist   it's their song, or they're on its team
     *   none     they haven't given it a counted listen
     *   private  their profile is private
     *   minor    under 18 (or no birth date on file)
     *   off      their "Show me on fan lists" switch is off
     *   hidden   they removed themselves from this song (they can undo it)
     *   unlisted kept off for another reason (removed by the artist, blocked,
     *            suspended...). Worded neutrally on purpose.
     */
    private Map<String, Object> me(SongInfo s, UUID viewerId) {
        Map<String, Object> me = new LinkedHashMap<>();
        if (viewerId.equals(s.artistId()) || isTeam(s.artistId(), viewerId)) {
            me.put("status", "artist");
            return me;
        }
        Long plays = jdbc.queryForObject(
            "SELECT COUNT(*) FROM song_plays WHERE song_id = ? AND user_id = ?", Long.class, s.songId(), viewerId);
        if (plays == null || plays == 0) {
            me.put("status", "none");
            return me;
        }
        List<Map<String, Object>> u = jdbc.queryForList(
            "SELECT COALESCE(public_profile, TRUE) AS pub, COALESCE(show_on_fan_lists, TRUE) AS shown, " +
            "       (date_of_birth IS NOT NULL AND date_of_birth <= CURRENT_DATE - INTERVAL '18 years') AS adult, " +
            "       (SELECT hidden_by FROM fan_list_hides WHERE song_id = ? AND user_id = ?) AS hidden_by " +
            "FROM users WHERE user_id = ?",
            s.songId(), viewerId, viewerId);
        if (u.isEmpty()) {
            me.put("status", "none");
            return me;
        }
        Map<String, Object> row = u.get(0);
        String status;
        if (!Boolean.TRUE.equals(row.get("pub"))) status = "private";
        else if (!Boolean.TRUE.equals(row.get("adult"))) status = "minor";
        else if (!Boolean.TRUE.equals(row.get("shown"))) status = "off";
        else if ("fan".equals(row.get("hidden_by"))) status = "hidden";
        else if (row.get("hidden_by") != null) status = "unlisted";
        else {
            Integer firstRank = rankOf(s, FIRST_ORDER, viewerId);
            Integer topRank = rankOf(s, TOP_ORDER, viewerId);
            if (firstRank == null && topRank == null) {
                status = "unlisted";
            } else {
                status = "listed";
                me.put("firstRank", firstRank);
                me.put("topRank", topRank);
            }
        }
        me.put("status", status);
        return me;
    }

    private boolean isTeam(UUID artistId, UUID userId) {
        Long n = jdbc.queryForObject(
            "SELECT COUNT(*) FROM artist_team_members WHERE artist_id = ? AND member_id = ? AND status = 'ACCEPTED'",
            Long.class, artistId, userId);
        return n != null && n > 0;
    }

    /** The listener takes themselves off this song's lists (hidden = true) or back on. */
    public void setSelfHidden(UUID songId, UUID userId, boolean hidden) {
        song(songId);
        if (hidden) {
            // An artist's removal stays an artist's removal.
            jdbc.update(
                "INSERT INTO fan_list_hides (song_id, user_id, hidden_by) VALUES (?, ?, 'fan') " +
                "ON CONFLICT (song_id, user_id) DO NOTHING",
                songId, userId);
        } else {
            jdbc.update("DELETE FROM fan_list_hides WHERE song_id = ? AND user_id = ? AND hidden_by = 'fan'",
                songId, userId);
        }
        log.info("[DayOnes] action={} song={} user={}", hidden ? "hide_self" : "unhide_self", songId, userId);
    }

    /** The song's artist (or staff) keeps a fan off this song's lists. */
    public void removeFan(UUID songId, UUID fanId, UUID requesterId, boolean isAdmin) {
        SongInfo s = song(songId);
        if (!isAdmin && !requesterId.equals(s.artistId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the song's artist can do that.");
        }
        jdbc.update(
            "INSERT INTO fan_list_hides (song_id, user_id, hidden_by) VALUES (?, ?, 'artist') " +
            "ON CONFLICT (song_id, user_id) DO UPDATE SET hidden_by = 'artist', created_at = NOW()",
            songId, fanId);
        log.info("[DayOnes] action=artist_remove song={} fan={} by={}", songId, fanId, requesterId);
    }

    /**
     * Listener profile "Called it": songs this person is a First fan on (one
     * of the first ten, by the same rules as the song page) that went on to
     * win, where they heard it on or before the day of its first award.
     * Newest win first. Someone who is off the fan lists (private profile,
     * "Show me on fan lists" off, under 18...) gets an empty list, so the
     * profile never shows what the song page wouldn't.
     *
     * Candidates are the award-winning songs they played, newest first win
     * first, capped at CALLED_IT_SCAN so a heavy listener can't make this slow.
     */
    public static final int CALLED_IT_SCAN = 40;

    public List<Map<String, Object>> calledIt(UUID userId, int limit) {
        long started = System.nanoTime();
        String sql =
            "WITH mine AS ( " +
            "  SELECT sp.song_id, MIN(" + PLAY_DAY + ") AS first_day " +
            "  FROM song_plays sp WHERE sp.user_id = ? GROUP BY sp.song_id " +
            "), wins AS ( " +
            "  SELECT a.target_id AS song_id, MIN(a.award_date) AS won_on " +
            "  FROM awards a WHERE a.target_type = 'song' " +
            "    AND a.target_id IN (SELECT song_id FROM mine) " +
            "  GROUP BY a.target_id " +
            ") " +
            "SELECT m.song_id, m.first_day, w.won_on, s.title, s.artwork_url, s.artist_id, " +
            "       COALESCE(NULLIF(trim(ar.display_name), ''), ar.username) AS artist_name " +
            "FROM mine m " +
            "JOIN wins w ON w.song_id = m.song_id " +
            "JOIN songs s ON s.song_id = m.song_id AND s.deleted_at IS NULL " +
            "LEFT JOIN users ar ON ar.user_id = s.artist_id " +
            "WHERE m.first_day <= w.won_on " +
            "ORDER BY w.won_on DESC LIMIT " + CALLED_IT_SCAN;
        List<Map<String, Object>> candidates = jdbc.queryForList(sql, zone(), userId);

        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> c : candidates) {
            if (out.size() >= limit) break;
            UUID songId = (UUID) c.get("song_id");
            SongInfo s;
            try {
                s = song(songId);
            } catch (ResponseStatusException gone) {
                continue;
            }
            Integer rank = rankOf(s, FIRST_ORDER, userId);
            if (rank == null || rank > LIST_SIZE) continue;

            Map<String, Object> win = firstWin(songId);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("songId", songId);
            m.put("title", c.get("title"));
            m.put("artistId", c.get("artist_id"));
            m.put("artistName", c.get("artist_name"));
            m.put("artworkUrl", c.get("artwork_url"));
            m.put("firstRank", rank);
            m.put("win", win);
            out.add(m);
        }
        log.debug("[DayOnes] action=called_it user={} scanned={} found={} ms={}", userId, candidates.size(), out.size(),
            (System.nanoTime() - started) / 1_000_000);
        return out;
    }
}
