package com.unis.scheduler;

import com.unis.service.AwardService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Gives past periods the winners they never had.
 *
 * <p>Until December 2026 awards were decided per genre only, and Unis itself
 * had no races. Every past period that has a genre winner gets its overall
 * winner here, and Unis gets all of its winners for those same periods.
 * Newest periods first, a small batch at a time, starting a minute after the
 * server does. Once nothing is left it stops looking until the next restart.
 * New periods never need this: RaceCloseScheduler decides them as they end.
 */
@Component
public class OverallRaceBackfill {

    private static final Logger log = LoggerFactory.getLogger(OverallRaceBackfill.class);
    private static final int PERIODS_PER_RUN = 60;

    private record Slot(UUID jurisdictionId, UUID intervalId, LocalDate awardDate, boolean unis) {}

    private static final String MISSING = """
        SELECT s.jurisdiction_id, s.interval_id, s.award_date, s.unis
        FROM (
            SELECT DISTINCT a.jurisdiction_id, a.interval_id, a.award_date, FALSE AS unis
            FROM awards a
            JOIN jurisdictions j ON j.jurisdiction_id = a.jurisdiction_id
            WHERE a.genre_id IS NOT NULL
              AND a.target_type IN ('song', 'artist')
              AND j.voting_enabled = TRUE
              AND j.parent_jurisdiction_id IS NOT NULL
            UNION ALL
            SELECT DISTINCT r.jurisdiction_id, a.interval_id, a.award_date, TRUE
            FROM awards a
            CROSS JOIN jurisdictions r
            WHERE r.parent_jurisdiction_id IS NULL
              AND r.name = 'Unis'
              AND r.voting_enabled = TRUE
              AND a.target_type IN ('song', 'artist')
        ) s
        WHERE NOT EXISTS (
            SELECT 1 FROM awards o
            WHERE o.genre_id IS NULL
              AND o.jurisdiction_id = s.jurisdiction_id
              AND o.interval_id = s.interval_id
              AND o.award_date = s.award_date)
        ORDER BY s.award_date DESC, s.unis DESC
        """;

    private final JdbcTemplate jdbc;
    private final AwardService awardService;
    private final Set<Slot> tried = new HashSet<>();
    private boolean done = false;

    public OverallRaceBackfill(JdbcTemplate jdbc, AwardService awardService) {
        this.jdbc = jdbc;
        this.awardService = awardService;
    }

    @Scheduled(initialDelay = 60_000, fixedDelay = 180_000)
    public void run() {
        if (done) return;
        try {
            List<Slot> batch = jdbc.query(MISSING, (rs, i) -> new Slot(
                        rs.getObject("jurisdiction_id", UUID.class),
                        rs.getObject("interval_id", UUID.class),
                        rs.getObject("award_date", LocalDate.class),
                        rs.getBoolean("unis")))
                .stream().filter(s -> !tried.contains(s)).limit(PERIODS_PER_RUN).toList();
            if (batch.isEmpty()) {
                done = true;
                log.info("[OverallBackfill] action=done tried={}", tried.size());
                return;
            }
            int created = 0;
            for (Slot s : batch) {
                tried.add(s);
                try {
                    created += awardService.fillPastPeriod(s.jurisdictionId(), s.intervalId(), s.awardDate(), s.unis());
                } catch (Exception e) {
                    log.error("[OverallBackfill] action=fill status=fail race={} interval={} date={} err={}",
                        s.jurisdictionId(), s.intervalId(), s.awardDate(), e.getMessage());
                }
            }
            log.info("[OverallBackfill] action=run periods={} winners={}", batch.size(), created);
        } catch (Exception e) {
            log.error("[OverallBackfill] action=run status=fail err={}", e.getMessage(), e);
        }
    }
}
