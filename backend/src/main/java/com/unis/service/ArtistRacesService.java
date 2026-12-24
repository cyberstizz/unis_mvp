package com.unis.service;

import com.unis.entity.VotingInterval;
import com.unis.repository.VotingIntervalRepository;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The dashboard's Races tab (Dec 2026 craft pass, Drop 4): the artist's place
 * in all six races at once, and every award they or their songs have won.
 *
 * <p>Places come from RankingService, the same formula that decides winners
 * and that every board shows. The board itself (who is ahead, who is behind)
 * is still GET /api/v1/awards/standings.
 */
@Service
public class ArtistRacesService {

    /** Shortest race first, the order the tab shows them in. */
    private static final List<String> INTERVALS =
        List.of("Daily", "Weekly", "Monthly", "Quarterly", "Midterm", "Annual");

    private final JdbcTemplate jdbc;
    private final RankingService ranking;
    private final RaceClockService raceClock;
    private final VotingIntervalRepository intervals;

    public ArtistRacesService(JdbcTemplate jdbc, RankingService ranking, RaceClockService raceClock,
                              VotingIntervalRepository intervals) {
        this.jdbc = jdbc;
        this.ranking = ranking;
        this.raceClock = raceClock;
        this.intervals = intervals;
    }

    /**
     * One row per race length, across every genre:
     *   period, closesAt, periodEnd
     *   live          someone has scored in it
     *   rank          the artist's place, or their best song's; null when they
     *                 haven't scored in it yet
     *   targetId      who holds that place (the artist, or the song)
     *   previousRank  only while the new race hasn't started: where they
     *                 finished the last one
     *
     * type is "artist" or "song". Cached for a minute, like the boards.
     */
    @Transactional(readOnly = true)
    @Cacheable(value = "leaderboards",
        key = "'places-' + #type + '-' + #artistId + '-' + #jurisdictionId + '-' + #viewDate")
    public List<Map<String, Object>> places(String type, UUID artistId, UUID jurisdictionId, LocalDate viewDate) {
        List<UUID> targets = "song".equals(type)
            ? jdbc.queryForList("SELECT song_id FROM songs WHERE artist_id = ? AND deleted_at IS NULL", UUID.class, artistId)
            : List.of(artistId);

        List<Map<String, Object>> out = new ArrayList<>();
        for (String name : INTERVALS) {
            if (intervals.findByName(name).map(VotingInterval::getIntervalId).isEmpty()) continue;
            LocalDate[] now = RaceClockService.periodContaining(name, viewDate);
            Map.Entry<UUID, Integer> best = best(type, jurisdictionId, now, targets);
            boolean live = best != null || hasScores(type, jurisdictionId, now);

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("period", name.toLowerCase(Locale.ROOT));
            row.put("live", live);
            row.put("rank", best == null ? null : best.getValue());
            row.put("targetId", best == null ? null : best.getKey());
            Map.Entry<UUID, Integer> last = live ? null
                : best(type, jurisdictionId, RaceClockService.previousPeriod(name, now), targets);
            row.put("previousRank", last == null ? null : last.getValue());
            row.put("closesAt", raceClock.closesAt(jurisdictionId, now[1]).toString());
            row.put("periodEnd", now[1].toString());
            out.add(row);
        }
        return out;
    }

    private Map.Entry<UUID, Integer> best(String type, UUID jurisdictionId, LocalDate[] period, List<UUID> targets) {
        return ranking.positions(type, jurisdictionId, null, period[0], period[1], targets)
            .entrySet().stream().min(Map.Entry.comparingByValue()).orElse(null);
    }

    private boolean hasScores(String type, UUID jurisdictionId, LocalDate[] period) {
        List<RankingService.Candidate> top =
            ranking.rankForDisplay(type, jurisdictionId, null, period[0], period[1], 1, 0);
        return !top.isEmpty() && top.get(0).totalPoints() > 0;
    }

    /** Where the artist competes: their home area, or null if they haven't set one. */
    public UUID homeOf(UUID artistId) {
        List<UUID> home = jdbc.queryForList(
            "SELECT jurisdiction_id FROM users WHERE user_id = ? AND jurisdiction_id IS NOT NULL", UUID.class, artistId);
        return home.isEmpty() ? null : home.get(0);
    }

    // Songs the artist deleted don't count, the same rule as the trophy case.
    private static final String WINS_FROM = """
        FROM awards a
        JOIN voting_intervals vi ON vi.interval_id = a.interval_id
        LEFT JOIN jurisdictions j ON j.jurisdiction_id = a.jurisdiction_id
        LEFT JOIN genres g ON g.genre_id = a.genre_id
        LEFT JOIN songs s ON a.target_type = 'song' AND s.song_id = a.target_id
        WHERE (a.target_type = 'artist' AND a.target_id = ?)
           OR (a.target_type = 'song' AND s.artist_id = ? AND s.deleted_at IS NULL)
        """;

    /** Every win, artist and song together, newest first. */
    @Transactional(readOnly = true)
    public Map<String, Object> wins(UUID artistId, int limit, int offset) {
        Integer total = jdbc.queryForObject("SELECT COUNT(*) " + WINS_FROM, Integer.class, artistId, artistId);
        List<Map<String, Object>> wins = jdbc.query(
            "SELECT a.award_id, a.target_type, a.award_date, vi.name AS interval_name, "
                + "j.name AS place, g.name AS genre, s.song_id, s.title, s.artwork_url "
                + WINS_FROM
                + " ORDER BY a.award_date DESC, vi.duration_days DESC, a.genre_id NULLS FIRST, a.award_id LIMIT ? OFFSET ?",
            (rs, i) -> {
                Map<String, Object> m = new LinkedHashMap<>();
                LocalDate date = rs.getObject("award_date", LocalDate.class);
                m.put("awardId", rs.getObject("award_id", UUID.class));
                m.put("type", rs.getString("target_type"));
                m.put("interval", rs.getString("interval_name").toLowerCase(Locale.ROOT));
                m.put("date", date == null ? null : date.toString());
                m.put("place", rs.getString("place"));
                m.put("genre", rs.getString("genre"));
                m.put("songId", rs.getObject("song_id", UUID.class));
                m.put("songTitle", rs.getString("title"));
                m.put("artworkUrl", rs.getString("artwork_url"));
                return m;
            }, artistId, artistId, Math.min(Math.max(limit, 1), 50), Math.max(offset, 0));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total == null ? 0 : total);
        out.put("wins", wins);
        return out;
    }
}
