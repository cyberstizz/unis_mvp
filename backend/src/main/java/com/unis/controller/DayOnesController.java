package com.unis.controller;

import com.unis.service.DayOnesService;
import com.unis.util.SecurityUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Day ones (DayOnesService): First fans and Top fans on every song page.
 *
 *   GET    /api/v1/media/song/{songId}/fans                public; "me" filled in when signed in
 *   POST   /api/v1/media/song/{songId}/fans/me/hidden      take myself off this song's lists
 *   DELETE /api/v1/media/song/{songId}/fans/me/hidden      put myself back
 *   POST   /api/v1/media/song/{songId}/fans/{userId}/remove  the song's artist (or staff) removes a fan
 *
 * Errors come back as {"error": "<plain words>"}.
 */
@RestController
@RequestMapping("/api/v1/media/song/{songId}/fans")
public class DayOnesController {

    private static final Logger log = LoggerFactory.getLogger(DayOnesController.class);

    private final DayOnesService dayOnes;

    public DayOnesController(DayOnesService dayOnes) {
        this.dayOnes = dayOnes;
    }

    @GetMapping
    public ResponseEntity<?> get(@PathVariable UUID songId) {
        return run("get", songId, () -> dayOnes.get(songId, viewerOrNull(), isAdmin()));
    }

    @PostMapping("/me/hidden")
    public ResponseEntity<?> hideMe(@PathVariable UUID songId) {
        return run("hide_self", songId, () -> {
            dayOnes.setSelfHidden(songId, SecurityUtils.getAuthenticatedUserId(), true);
            return Map.of("hidden", true);
        });
    }

    @DeleteMapping("/me/hidden")
    public ResponseEntity<?> unhideMe(@PathVariable UUID songId) {
        return run("unhide_self", songId, () -> {
            dayOnes.setSelfHidden(songId, SecurityUtils.getAuthenticatedUserId(), false);
            return Map.of("hidden", false);
        });
    }

    @PostMapping("/{userId}/remove")
    public ResponseEntity<?> removeFan(@PathVariable UUID songId, @PathVariable UUID userId) {
        return run("artist_remove", songId, () -> {
            dayOnes.removeFan(songId, userId, SecurityUtils.getAuthenticatedUserId(), isAdmin());
            return Map.of("removed", true);
        });
    }

    private ResponseEntity<?> run(String action, UUID songId, Supplier<Object> work) {
        try {
            return ResponseEntity.ok(work.get());
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(Map.of("error", String.valueOf(e.getReason())));
        } catch (Exception e) {
            log.error("[DayOnes] action={} status=error song={} err={}", action, songId, e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "Something went wrong with the fan lists. Try again."));
        }
    }

    /** The signed-in viewer, or null on this public read when signed out. */
    private static UUID viewerOrNull() {
        try {
            return SecurityUtils.getAuthenticatedUserId();
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isAdmin() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }
}
