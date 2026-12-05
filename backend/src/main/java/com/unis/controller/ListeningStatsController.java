package com.unis.controller;

import com.unis.service.ListenTimeService;
import com.unis.service.ListeningStatsService;
import com.unis.util.SecurityUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Your stats and Rewind. Every route is the signed-in listener's own data
 * (they're under /api/v1/**, which SecurityConfig already requires a login
 * for), so there's no user id in any path.
 *
 *   POST   /api/v1/stats/listen                 {songId, seconds}  the player's listening-time report
 *   GET    /api/v1/stats/me?period=weeks|year   the stats page
 *   GET    /api/v1/stats/rewind/status          Home banner + past Rewinds
 *   GET    /api/v1/stats/rewind/{year}          one Rewind (opens Dec 1)
 *   GET    /api/v1/stats/hidden                 what they hid from their stats
 *   POST   /api/v1/stats/hidden                 {type: song|artist, id}
 *   DELETE /api/v1/stats/hidden/{type}/{id}
 *
 * Errors come back as {"error": "<plain words>"}.
 */
@RestController
@RequestMapping("/api/v1/stats")
public class ListeningStatsController {

    private static final Logger log = LoggerFactory.getLogger(ListeningStatsController.class);

    private final ListeningStatsService stats;
    private final ListenTimeService listenTime;

    public ListeningStatsController(ListeningStatsService stats, ListenTimeService listenTime) {
        this.stats = stats;
        this.listenTime = listenTime;
    }

    @PostMapping("/listen")
    public ResponseEntity<?> listen(@RequestBody Map<String, Object> body) {
        // Never an error the player has to handle: a bad report is just ignored.
        try {
            UUID songId = UUID.fromString(String.valueOf(body.get("songId")));
            double seconds = body.get("seconds") instanceof Number n ? n.doubleValue() : 0;
            int kept = listenTime.record(SecurityUtils.getAuthenticatedUserId(), songId, seconds);
            return ResponseEntity.ok(Map.of("kept", kept));
        } catch (Exception e) {
            log.debug("[Stats] action=listen status=ignored err={}", e.getMessage());
            return ResponseEntity.ok(Map.of("kept", 0));
        }
    }

    @GetMapping("/me")
    public ResponseEntity<?> me(@RequestParam(defaultValue = "weeks") String period) {
        return run("me", () -> stats.summary(SecurityUtils.getAuthenticatedUserId(), period));
    }

    @GetMapping("/rewind/status")
    public ResponseEntity<?> rewindStatus() {
        return run("rewind_status", () -> stats.rewindStatus(SecurityUtils.getAuthenticatedUserId()));
    }

    @GetMapping("/rewind/{year}")
    public ResponseEntity<?> rewind(@PathVariable int year) {
        return run("rewind", () -> stats.rewind(SecurityUtils.getAuthenticatedUserId(), year));
    }

    @GetMapping("/hidden")
    public ResponseEntity<?> hidden() {
        return run("hidden", () -> stats.hidden(SecurityUtils.getAuthenticatedUserId()));
    }

    @PostMapping("/hidden")
    public ResponseEntity<?> hide(@RequestBody Map<String, Object> body) {
        return run("hide", () -> {
            stats.setHidden(SecurityUtils.getAuthenticatedUserId(), String.valueOf(body.get("type")),
                UUID.fromString(String.valueOf(body.get("id"))), true);
            return Map.of("hidden", true);
        });
    }

    @DeleteMapping("/hidden/{type}/{id}")
    public ResponseEntity<?> unhide(@PathVariable String type, @PathVariable UUID id) {
        return run("unhide", () -> {
            stats.setHidden(SecurityUtils.getAuthenticatedUserId(), type, id, false);
            return Map.of("hidden", false);
        });
    }

    private ResponseEntity<?> run(String action, Supplier<Object> work) {
        try {
            return ResponseEntity.ok(work.get());
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(Map.of("error", String.valueOf(e.getReason())));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "That request didn't make sense. Try again."));
        } catch (Exception e) {
            log.error("[Stats] action={} status=error err={}", action, e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "Your stats didn't load. Try again."));
        }
    }
}
