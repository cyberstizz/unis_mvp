package com.unis.controller;

import com.unis.dto.AwardTallyDto;
import com.unis.repository.AwardTallyRepository;
import com.unis.service.AwardCardService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Artist award tallies for the artist page medal rails.
 *
 * <p><b>GET /api/v1/users/{artistId}/awards</b>
 *
 * <p>This path is what {@code artistpage.jsx} has been calling all along. It
 * was never implemented, so the request 404'd, the frontend's
 * {@code .catch(() => ({ data: [] }))} swallowed it, and the medal rail
 * silently rendered nothing. This controller fills that gap.
 *
 * <p>Lives in its own class rather than inside {@code UserController} so the
 * feature drops in without editing any existing file. Spring resolves this
 * fine: the base path is shared, but no other controller maps
 * {@code GET /{userId}/awards}.
 *
 * <p>★ Dec 2026: each row also carries its newest win (award id, date,
 * period, and the song for song awards) for the foil trophy case.
 *
 * <p>Read-only and public, matching the other artist-page reads
 * (followers/count, photos) — guests browsing an artist should see the same
 * prestige a logged-in fan sees.
 */
@RestController
@RequestMapping("/api/v1/users")
public class ArtistAwardTallyController {

    private static final Logger log = LoggerFactory.getLogger(ArtistAwardTallyController.class);

    private final AwardTallyRepository awardTallyRepository;
    private final JdbcTemplate jdbc;

    public ArtistAwardTallyController(AwardTallyRepository awardTallyRepository, JdbcTemplate jdbc) {
        this.awardTallyRepository = awardTallyRepository;
        this.jdbc = jdbc;
    }

    /**
     * ★ Foil trophy case (Dec 2026): the newest win in each slot (artist or
     * song × interval), one row per slot. Same song rules as the tally:
     * soft-deleted songs don't count.
     */
    private static final String LATEST_SQL =
            "SELECT DISTINCT ON (a.target_type, vi.name) " +
            "  a.target_type, LOWER(vi.name) AS interval_key, vi.name AS interval_name, " +
            "  a.award_id, a.award_date, s.song_id, s.title AS song_title, s.artwork_url " +
            "FROM awards a " +
            "JOIN voting_intervals vi ON vi.interval_id = a.interval_id " +
            "LEFT JOIN songs s ON a.target_type = 'song' AND s.song_id = a.target_id " +
            "WHERE (a.target_type = 'artist' AND a.target_id = ?) " +
            "   OR (a.target_type = 'song' AND s.artist_id = ? AND s.deleted_at IS NULL) " +
            "ORDER BY a.target_type, vi.name, a.award_date DESC";

    /** Adds the newest win to each tally row. A failure here leaves the counts alone. */
    private void attachLatest(UUID artistId, List<AwardTallyDto> tally) {
        try {
            Map<String, AwardTallyDto> bySlot = new HashMap<>();
            for (AwardTallyDto t : tally) bySlot.put(t.getEntity() + "-" + t.getInterval(), t);
            jdbc.query(LATEST_SQL, rs -> {
                AwardTallyDto t = bySlot.get(rs.getString("target_type") + "-" + rs.getString("interval_key"));
                if (t == null) return;
                LocalDate date = rs.getObject("award_date", LocalDate.class);
                t.setLatestAwardId(rs.getObject("award_id", UUID.class));
                t.setLatestAwardDate(date == null ? null : date.toString());
                t.setPeriodLabel(AwardCardService.periodLabel(rs.getString("interval_name"), date));
                t.setSongId(rs.getObject("song_id", UUID.class));
                t.setSongTitle(rs.getString("song_title"));
                t.setArtworkUrl(rs.getString("artwork_url"));
            }, artistId, artistId);
        } catch (Exception e) {
            log.warn("[Awards] action=tally-latest status=fail artistId={} err={}", artistId, e.getMessage());
        }
    }

    @GetMapping("/{artistId}/awards")
    public ResponseEntity<List<AwardTallyDto>> getArtistAwardTally(@PathVariable UUID artistId) {
        try {
            List<AwardTallyDto> tally = new ArrayList<>();
            tally.addAll(awardTallyRepository.tallyArtistAwards(artistId));
            tally.addAll(awardTallyRepository.tallySongAwards(artistId));
            attachLatest(artistId, tally);

            long totalWins = tally.stream().mapToLong(AwardTallyDto::getCount).sum();
            log.info("[Awards] action=tally status=ok artistId={} rows={} totalWins={}",
                    artistId, tally.size(), totalWins);

            return ResponseEntity.ok(tally);
        } catch (Exception e) {
            // An artist page must still render if the tally fails — return an
            // empty rail rather than breaking the whole page load.
            log.error("[Awards] action=tally status=fail artistId={} err={}",
                    artistId, e.getMessage(), e);
            return ResponseEntity.ok(Collections.emptyList());
        }
    }
}