package com.unis.controller;

import com.unis.service.ListenerProfileService;
import com.unis.util.SecurityUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The listener profile (ListenerProfileService).
 *
 *   GET    /api/v1/users/{userId}/listener-profile   public; filled in for the signed-in viewer
 *   POST   /api/v1/users/me/top-four/{songId}        pin a song (first free spot)
 *   DELETE /api/v1/users/me/top-four/{songId}        unpin it
 *   PUT    /api/v1/users/me/top-four                 {"songIds": [...]} the whole list, in order
 *
 * Errors come back as {"error": "<plain words>"}.
 */
@RestController
@RequestMapping("/api/v1/users")
public class ListenerProfileController {

    private static final Logger log = LoggerFactory.getLogger(ListenerProfileController.class);

    private final ListenerProfileService profiles;

    public ListenerProfileController(ListenerProfileService profiles) {
        this.profiles = profiles;
    }

    @GetMapping("/{userId}/listener-profile")
    public ResponseEntity<?> get(@PathVariable UUID userId) {
        return run("get", () -> profiles.get(userId, viewerOrNull()));
    }

    @PostMapping("/me/top-four/{songId}")
    public ResponseEntity<?> pin(@PathVariable UUID songId) {
        return run("pin", () -> profiles.pin(SecurityUtils.getAuthenticatedUserId(), songId));
    }

    @DeleteMapping("/me/top-four/{songId}")
    public ResponseEntity<?> unpin(@PathVariable UUID songId) {
        return run("unpin", () -> {
            profiles.unpin(SecurityUtils.getAuthenticatedUserId(), songId);
            return Map.of("pinned", false);
        });
    }

    @PutMapping("/me/top-four")
    public ResponseEntity<?> replace(@RequestBody Map<String, List<UUID>> body) {
        return run("replace", () -> Map.of("songs",
            profiles.replace(SecurityUtils.getAuthenticatedUserId(), body == null ? null : body.get("songIds"))));
    }

    private ResponseEntity<?> run(String action, Supplier<Object> work) {
        try {
            return ResponseEntity.ok(work.get());
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(Map.of("error", String.valueOf(e.getReason())));
        } catch (Exception e) {
            log.error("[ListenerProfile] action={} status=error err={}", action, e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "Something went wrong with this profile. Try again."));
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
}
