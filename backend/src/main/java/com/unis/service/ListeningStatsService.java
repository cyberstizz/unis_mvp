package com.unis.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Your stats and Rewind: a listener's own numbers, for their eyes only.
 *
 *   summary(user, "weeks")  the last 4 weeks (28 New York days, today included)
 *   summary(user, "year")   Jan 1 to today
 *   rewind(user, year)      Jan 1 to Nov 30 of that year; opens Dec 1
 *
 * Read-only over existing tables (song_plays, songs, users, votes, awards,
 * jurisdictions, genres) plus listen_time and stats_hidden. It writes nothing
 * but stats_hidden, so nothing else on Unis changes because of it.
 *
 * Only real plays count (a song_plays row = 30 s of listening). Songs and
 * artists the listener hid from their stats are left out of every number
 * here, and nowhere else. Removed songs are left out too.
 */
@Service
public class ListeningStatsService {

    private static final Logger log = LoggerFactory.getLogger(ListeningStatsService.class);

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final String NY_ID = "America/New_York";

    public static final int MIN_PLAYS = 10;          // stats page
    public static final int MIN_PLAYS_REWIND = 50;   // Rewind
    public static final int REWIND_BANNER_DAYS_INTO_JAN = 15;

    private final JdbcTemplate jdbc;
    private final PlusService plusService;

    public ListeningStatsService(JdbcTemplate jdbc, PlusService plusService) {
        this.jdbc = jdbc;
        this.plusService = plusService;
    }

    // ── The listener's plays in range, hidden and removed songs left out ──
    // As a CTE named p. Params: serverZone, userId, fromTs, toTs.
    private static final String P_CTE = """
            p AS (
                SELECT sp.song_id, s.artist_id, s.genre_id, s.jurisdiction_id, sp.played_at,
                       CAST((sp.played_at AT TIME ZONE CAST(? AS text)) AT TIME ZONE '%s' AS date) AS d
                FROM song_plays sp
                JOIN songs s ON s.song_id = sp.song_id
                WHERE sp.user_id = ? AND sp.played_at >= ? AND sp.played_at < ?
                  AND s.deleted_at IS NULL
                  AND NOT EXISTS (SELECT 1 FROM stats_hidden h
                                  WHERE h.user_id = sp.user_id
                                    AND ((h.target_type = 'song' AND h.target_id = sp.song_id)
                                      OR (h.target_type = 'artist' AND h.target_id = s.artist_id)))
            )
            """.formatted(NY_ID);

    /** One period: the bounds in New York days, inclusive. */
    private record Range(UUID userId, LocalDate from, LocalDate to) {
        LocalDateTime fromTs() { return from.atStartOfDay(NY).withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime(); }
        LocalDateTime toTs() { return to.plusDays(1).atStartOfDay(NY).withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime(); }
        Object[] pParams() { return new Object[] { ZoneId.systemDefault().getId(), userId, Timestamp.valueOf(fromTs()), Timestamp.valueOf(toTs()) }; }
    }

    private static Object[] concat(Object[]... parts) {
        List<Object> all = new ArrayList<>();
        for (Object[] p : parts) Collections.addAll(all, p);
        return all.toArray();
    }

    // ════════════════════════════════════════════════════════════════════
    // PUBLIC
    // ════════════════════════════════════════════════════════════════════

    public Map<String, Object> summary(UUID userId, String period) {
        LocalDate today = LocalDate.now(NY);
        boolean year = "year".equals(period);
        LocalDate from = year ? today.withDayOfYear(1) : today.minusDays(27);
        Map<String, Object> out = build(new Range(userId, from, today), MIN_PLAYS, year);
        out.put("period", year ? "year" : "weeks");
        return out;
    }

    public Map<String, Object> rewind(UUID userId, int year) {
        LocalDate today = LocalDate.now(NY);
        LocalDate opens = LocalDate.of(year, 12, 1);
        if (today.isBefore(opens)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Rewind " + year + " opens December 1.");
        }
        Range r = new Range(userId, LocalDate.of(year, 1, 1), LocalDate.of(year, 11, 30));
        Map<String, Object> out = build(r, MIN_PLAYS_REWIND, true);
        out.put("year", year);
        return out;
    }

    /**
     * For the Home banner and the stats page's "Past Rewinds":
     *   bannerYear  the Rewind to promote now (Dec 1 – Jan 15), or null
     *   available   the listener has enough plays for that Rewind
     *   years       every Rewind they can open, newest first
     */
    public Map<String, Object> rewindStatus(UUID userId) {
        LocalDate today = LocalDate.now(NY);
        Integer bannerYear = null;
        if (today.getMonthValue() == 12) bannerYear = today.getYear();
        else if (today.getMonthValue() == 1 && today.getDayOfMonth() <= REWIND_BANNER_DAYS_INTO_JAN) bannerYear = today.getYear() - 1;
        int latestOpen = today.getMonthValue() == 12 ? today.getYear() : today.getYear() - 1;

        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT CAST(EXTRACT(YEAR FROM d) AS int) AS y, COUNT(*) AS n FROM (" +
            "  SELECT CAST((played_at AT TIME ZONE CAST(? AS text)) AT TIME ZONE '" + NY_ID + "' AS date) AS d" +
            "  FROM song_plays WHERE user_id = ?" +
            ") x WHERE EXTRACT(MONTH FROM d) <= 11 GROUP BY 1 ORDER BY 1 DESC",
            ZoneId.systemDefault().getId(), userId);

        List<Integer> years = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            int y = ((Number) row.get("y")).intValue();
            long n = ((Number) row.get("n")).longValue();
            if (y <= latestOpen && n >= MIN_PLAYS_REWIND) years.add(y);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("bannerYear", bannerYear);
        out.put("available", bannerYear != null && years.contains(bannerYear));
        out.put("years", years);
        return out;
    }

    public List<Map<String, Object>> hidden(UUID userId) {
        return jdbc.queryForList(
            "SELECT h.target_type AS \"type\", h.target_id AS \"id\", " +
            "       COALESCE(s.title, COALESCE(NULLIF(trim(u.display_name), ''), u.username), 'Removed') AS \"name\" " +
            "FROM stats_hidden h " +
            "LEFT JOIN songs s ON h.target_type = 'song' AND s.song_id = h.target_id " +
            "LEFT JOIN users u ON h.target_type = 'artist' AND u.user_id = h.target_id " +
            "WHERE h.user_id = ? ORDER BY h.created_at DESC",
            userId);
    }

    public void setHidden(UUID userId, String type, UUID targetId, boolean hide) {
        if (!"song".equals(type) && !"artist".equals(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "You can hide a song or an artist.");
        }
        if (hide) {
            jdbc.update("INSERT INTO stats_hidden (user_id, target_type, target_id) VALUES (?, ?, ?) " +
                        "ON CONFLICT (user_id, target_type, target_id) DO NOTHING", userId, type, targetId);
        } else {
            jdbc.update("DELETE FROM stats_hidden WHERE user_id = ? AND target_type = ? AND target_id = ?",
                        userId, type, targetId);
        }
        log.info("[Stats] action={} user={} type={} target={}", hide ? "hide" : "unhide", userId, type, targetId);
    }

    // ════════════════════════════════════════════════════════════════════
    // THE NUMBERS
    // ════════════════════════════════════════════════════════════════════

    private Map<String, Object> build(Range r, int minPlays, boolean yearView) {
        long started = System.nanoTime();
        Object[] pp = r.pParams();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", r.from().toString());
        out.put("to", r.to().toString());

        Map<String, Object> totals = jdbc.queryForMap(
            "WITH " + P_CTE + "SELECT COUNT(*) AS plays, COUNT(DISTINCT song_id) AS songs, COUNT(DISTINCT artist_id) AS artists FROM p",
            pp);
        long plays = ((Number) totals.get("plays")).longValue();
        out.put("plays", plays);
        out.put("minPlays", minPlays);
        out.put("enough", plays >= minPlays);
        if (plays < minPlays) return out;

        out.put("songs", ((Number) totals.get("songs")).longValue());
        out.put("artists", ((Number) totals.get("artists")).longValue());

        // Listening time: only what the player reported (listen_time).
        // Null when nothing was reported in the period (before this feature).
        Long secs = jdbc.queryForObject(
            "SELECT COALESCE(SUM(lt.seconds), 0) FROM listen_time lt " +
            "JOIN songs s ON s.song_id = lt.song_id " +
            "WHERE lt.user_id = ? AND lt.day BETWEEN ? AND ? AND s.deleted_at IS NULL " +
            "  AND NOT EXISTS (SELECT 1 FROM stats_hidden h WHERE h.user_id = lt.user_id " +
            "      AND ((h.target_type = 'song' AND h.target_id = lt.song_id) " +
            "        OR (h.target_type = 'artist' AND h.target_id = s.artist_id)))",
            Long.class, r.userId(), Date.valueOf(r.from()), Date.valueOf(r.to()));
        out.put("listenedSeconds", secs != null && secs > 0 ? secs : null);
        out.put("days", r.to().toEpochDay() - r.from().toEpochDay() + 1);

        out.put("topArtists", jdbc.queryForList(
            "WITH " + P_CTE +
            "SELECT p.artist_id AS \"id\", COALESCE(NULLIF(trim(u.display_name), ''), u.username) AS \"name\", u.photo_url AS \"photoUrl\", COUNT(*) AS \"plays\" " +
            "FROM p JOIN users u ON u.user_id = p.artist_id " +
            "GROUP BY p.artist_id, u.username, u.display_name, u.photo_url " +
            "ORDER BY COUNT(*) DESC, MAX(p.played_at) DESC LIMIT 5", pp));

        out.put("topSongs", jdbc.queryForList(
            "WITH " + P_CTE +
            "SELECT p.song_id AS \"id\", s.title AS \"title\", s.artwork_url AS \"artworkUrl\", s.file_url AS \"fileUrl\", " +
            "       s.duration AS \"duration\", s.artist_id AS \"artistId\", COALESCE(NULLIF(trim(u.display_name), ''), u.username) AS \"artistName\", COUNT(*) AS \"plays\" " +
            "FROM p JOIN songs s ON s.song_id = p.song_id JOIN users u ON u.user_id = s.artist_id " +
            "GROUP BY p.song_id, s.title, s.artwork_url, s.file_url, s.duration, s.artist_id, u.username, u.display_name " +
            "ORDER BY COUNT(*) DESC, MAX(p.played_at) DESC LIMIT 5", pp));

        Long newArtists = jdbc.queryForObject(
            "WITH " + P_CTE +
            "SELECT COUNT(DISTINCT p.artist_id) FROM p WHERE NOT EXISTS (" +
            "  SELECT 1 FROM song_plays sp2 JOIN songs s2 ON s2.song_id = sp2.song_id " +
            "  WHERE sp2.user_id = ? AND s2.artist_id = p.artist_id AND sp2.played_at < ?)",
            Long.class, concat(pp, new Object[] { r.userId(), Timestamp.valueOf(r.fromTs()) }));
        out.put("newArtists", newArtists == null ? 0 : newArtists);

        out.put("local", local(r, pp));
        out.put("topGenre", topGenre(pp, plays));
        out.put("streak", streak(pp));
        out.put("newFind", yearView ? null : newFind(r, pp));
        out.put("bestMonth", yearView ? bestMonth(pp) : null);
        out.put("votes", votes(r));
        out.put("dayOnes", dayOnes(r));
        out.put("supporting", supporting(r.userId()));

        log.debug("[Stats] action=build user={} from={} to={} plays={} ms={}", r.userId(), r.from(), r.to(), plays,
            (System.nanoTime() - started) / 1_000_000);
        return out;
    }

    /** Share of plays (and artists) from the listener's own area, sub-areas included. */
    private Map<String, Object> local(Range r, Object[] pp) {
        List<Map<String, Object>> me = jdbc.queryForList(
            "SELECT u.jurisdiction_id, j.name FROM users u LEFT JOIN jurisdictions j ON j.jurisdiction_id = u.jurisdiction_id WHERE u.user_id = ?",
            r.userId());
        if (me.isEmpty() || me.get(0).get("jurisdiction_id") == null) return null;
        UUID area = (UUID) me.get(0).get("jurisdiction_id");
        Map<String, Object> row = jdbc.queryForMap(
            "WITH RECURSIVE area AS (" +
            "  SELECT jurisdiction_id FROM jurisdictions WHERE jurisdiction_id = ?" +
            "  UNION SELECT j.jurisdiction_id FROM jurisdictions j JOIN area a ON j.parent_jurisdiction_id = a.jurisdiction_id" +
            "), " + P_CTE +
            "SELECT COUNT(*) FILTER (WHERE p.jurisdiction_id IN (SELECT jurisdiction_id FROM area)) AS local_plays, " +
            "       COUNT(*) AS plays, " +
            "       COUNT(DISTINCT p.artist_id) FILTER (WHERE p.jurisdiction_id IN (SELECT jurisdiction_id FROM area)) AS local_artists " +
            "FROM p",
            concat(new Object[] { area }, pp));
        long all = ((Number) row.get("plays")).longValue();
        long loc = ((Number) row.get("local_plays")).longValue();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("areaName", me.get(0).get("name"));
        m.put("percent", all == 0 ? 0 : Math.round(loc * 100.0 / all));
        m.put("localArtists", ((Number) row.get("local_artists")).longValue());
        return m;
    }

    private Map<String, Object> topGenre(Object[] pp, long plays) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "WITH " + P_CTE +
            "SELECT g.name, COUNT(*) AS n FROM p JOIN genres g ON g.genre_id = p.genre_id " +
            "GROUP BY g.name ORDER BY n DESC LIMIT 1", pp);
        if (rows.isEmpty()) return null;
        long n = ((Number) rows.get(0).get("n")).longValue();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", rows.get(0).get("name"));
        m.put("percent", Math.round(n * 100.0 / plays));
        return m;
    }

    /** Longest run of days in a row with the same artist (2 days or more). */
    private Map<String, Object> streak(Object[] pp) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "WITH " + P_CTE + "SELECT DISTINCT artist_id, d FROM p ORDER BY artist_id, d", pp);
        UUID bestArtist = null;
        int best = 1;
        LocalDate bestStart = null;
        UUID cur = null;
        LocalDate prev = null;
        LocalDate runStart = null;
        int run = 0;
        for (Map<String, Object> row : rows) {
            UUID a = (UUID) row.get("artist_id");
            LocalDate d = ((Date) row.get("d")).toLocalDate();
            if (a.equals(cur) && prev != null && d.equals(prev.plusDays(1))) {
                run++;
            } else {
                cur = a;
                run = 1;
                runStart = d;
            }
            prev = d;
            if (run > best) {
                best = run;
                bestArtist = a;
                bestStart = runStart;
            }
        }
        if (bestArtist == null) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("artistId", bestArtist);
        m.put("artistName", jdbc.queryForObject("SELECT COALESCE(NULLIF(trim(users.display_name), ''), users.username) FROM users WHERE user_id = ?", String.class, bestArtist));
        m.put("days", best);
        m.put("start", bestStart.toString());
        return m;
    }

    /** The artist first heard in this period that the listener played most. */
    private Map<String, Object> newFind(Range r, Object[] pp) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "WITH " + P_CTE +
            "SELECT x.artist_id, x.first_d, x.rnk, COALESCE(NULLIF(trim(u.display_name), ''), u.username) AS username FROM (" +
            "  SELECT p.artist_id, MIN(p.d) AS first_d, COUNT(*) AS n, RANK() OVER (ORDER BY COUNT(*) DESC) AS rnk" +
            "  FROM p GROUP BY p.artist_id" +
            ") x JOIN users u ON u.user_id = x.artist_id " +
            "WHERE NOT EXISTS (SELECT 1 FROM song_plays sp2 JOIN songs s2 ON s2.song_id = sp2.song_id " +
            "                  WHERE sp2.user_id = ? AND s2.artist_id = x.artist_id AND sp2.played_at < ?) " +
            "ORDER BY x.n DESC LIMIT 1",
            concat(pp, new Object[] { r.userId(), Timestamp.valueOf(r.fromTs()) }));
        if (rows.isEmpty()) return null;
        Map<String, Object> row = rows.get(0);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("artistId", row.get("artist_id"));
        m.put("artistName", row.get("username"));
        m.put("firstDate", String.valueOf(row.get("first_d")));
        m.put("rank", ((Number) row.get("rnk")).intValue());
        return m;
    }

    private Map<String, Object> bestMonth(Object[] pp) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "WITH " + P_CTE +
            "SELECT CAST(EXTRACT(MONTH FROM d) AS int) AS m, COUNT(*) AS n FROM p GROUP BY 1 ORDER BY n DESC LIMIT 1", pp);
        if (rows.isEmpty()) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("month", ((Number) rows.get(0).get("m")).intValue());
        m.put("plays", ((Number) rows.get(0).get("n")).longValue());
        return m;
    }

    /**
     * Votes cast in the period, and how many picks won their race: an award
     * for the same song or artist, race length and area, closing at the end of
     * the period the vote was cast in (RaceClockService.periodContaining).
     */
    private Map<String, Object> votes(Range r) {
        List<Map<String, Object>> vs = jdbc.queryForList(
            "SELECT v.target_id, v.interval_id, v.jurisdiction_id, v.vote_date, vi.name AS interval_name " +
            "FROM votes v LEFT JOIN voting_intervals vi ON vi.interval_id = v.interval_id " +
            "WHERE v.user_id = ? AND v.vote_date BETWEEN ? AND ?",
            r.userId(), Date.valueOf(r.from()), Date.valueOf(r.to()));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("cast", vs.size());
        if (vs.isEmpty()) {
            m.put("won", 0);
            return m;
        }

        Set<UUID> targets = new HashSet<>();
        for (Map<String, Object> v : vs) targets.add((UUID) v.get("target_id"));
        List<UUID> ids = new ArrayList<>(targets);
        if (ids.size() > 1000) ids = ids.subList(0, 1000);
        String marks = String.join(",", Collections.nCopies(ids.size(), "?"));
        Set<String> wins = new HashSet<>();
        for (Map<String, Object> a : jdbc.queryForList(
                "SELECT target_id, interval_id, jurisdiction_id, award_date FROM awards WHERE target_id IN (" + marks + ")",
                ids.toArray())) {
            wins.add(a.get("target_id") + "|" + a.get("interval_id") + "|" + a.get("jurisdiction_id") + "|" + a.get("award_date"));
        }

        int won = 0;
        for (Map<String, Object> v : vs) {
            LocalDate voted = ((Date) v.get("vote_date")).toLocalDate();
            LocalDate closes = RaceClockService.periodContaining((String) v.get("interval_name"), voted)[1];
            String key = v.get("target_id") + "|" + v.get("interval_id") + "|" + v.get("jurisdiction_id") + "|" + Date.valueOf(closes);
            if (wins.contains(key)) won++;
        }
        m.put("won", won);
        return m;
    }

    /**
     * First fans spots earned in the period: songs the listener first played
     * in it where they rank in the top ten, by the same rules as the song
     * page (DayOnesService.ELIGIBLE, written here with column references; keep
     * the two in step). calledIt = those heard on or before the song's first win.
     */
    private Map<String, Object> dayOnes(Range r) {
        String eligible = """
                u.deleted_at IS NULL
                AND COALESCE(u.public_profile, TRUE)
                AND COALESCE(u.show_on_fan_lists, TRUE)
                AND NOT COALESCE(u.exclude_from_metrics, FALSE)
                AND u.date_of_birth IS NOT NULL
                AND u.date_of_birth <= CURRENT_DATE - INTERVAL '18 years'
                AND u.user_id <> s.artist_id
                AND NOT EXISTS (SELECT 1 FROM artist_team_members t
                                WHERE t.artist_id = s.artist_id AND t.member_id = u.user_id AND t.status = 'ACCEPTED')
                AND NOT EXISTS (SELECT 1 FROM user_blocks b
                                WHERE b.blocker_id = s.artist_id AND b.blocked_id = u.user_id)
                AND NOT EXISTS (SELECT 1 FROM fan_list_hides h
                                WHERE h.song_id = f.song_id AND h.user_id = u.user_id)
                AND NOT EXISTS (SELECT 1 FROM account_suspensions su
                                WHERE su.user_id = u.user_id AND su.lifted_at IS NULL
                                  AND (su.expires_at IS NULL OR su.expires_at > NOW()))
                """;
        List<Map<String, Object>> rows = jdbc.queryForList(
            "WITH mine AS (" +
            "  SELECT song_id FROM song_plays WHERE user_id = ? GROUP BY song_id " +
            "  HAVING MIN(played_at) >= ? AND MIN(played_at) < ?" +
            "), firsts AS (" +
            "  SELECT sp.song_id, sp.user_id, MIN(sp.played_at) AS first_at FROM song_plays sp " +
            "  WHERE sp.song_id IN (SELECT song_id FROM mine) AND sp.user_id IS NOT NULL " +
            "  GROUP BY sp.song_id, sp.user_id" +
            "), ranked AS (" +
            "  SELECT f.song_id, f.user_id, f.first_at, " +
            "         ROW_NUMBER() OVER (PARTITION BY f.song_id ORDER BY f.first_at, f.user_id) AS rnk " +
            "  FROM firsts f JOIN users u ON u.user_id = f.user_id JOIN songs s ON s.song_id = f.song_id " +
            "  WHERE s.deleted_at IS NULL AND " + eligible +
            ") " +
            "SELECT r.song_id, r.first_at, " +
            "       (SELECT MIN(a.award_date) FROM awards a WHERE a.target_type = 'song' AND a.target_id = r.song_id) AS won_on " +
            "FROM ranked r WHERE r.user_id = ? AND r.rnk <= " + DayOnesService.LIST_SIZE,
            r.userId(), Timestamp.valueOf(r.fromTs()), Timestamp.valueOf(r.toTs()), r.userId());

        int calledIt = 0;
        for (Map<String, Object> row : rows) {
            Object wonOn = row.get("won_on");
            if (!(wonOn instanceof Date won)) continue;
            LocalDate heard = ((Timestamp) row.get("first_at")).toLocalDateTime()
                .atZone(ZoneId.systemDefault()).withZoneSameInstant(NY).toLocalDate();
            if (!heard.isAfter(won.toLocalDate())) calledIt++;
        }
        Map<String, Object> m = new HashMap<>();
        m.put("spots", rows.size());
        m.put("calledIt", calledIt);
        return m;
    }

    private Map<String, Object> supporting(UUID userId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT a.user_id AS \"id\", COALESCE(NULLIF(trim(a.display_name), ''), a.username) AS \"name\", a.photo_url AS \"photoUrl\" " +
            "FROM users me JOIN users a ON a.user_id = me.supported_artist_id " +
            "WHERE me.user_id = ? AND a.deleted_at IS NULL",
            userId);
        if (rows.isEmpty()) return null;
        Map<String, Object> m = new LinkedHashMap<>(rows.get(0));
        boolean plus;
        try {
            plus = plusService.isPlus(userId);
        } catch (Exception e) {
            plus = false;
        }
        m.put("plus", plus);
        return m;
    }
}
