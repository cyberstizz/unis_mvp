package com.unis.controller;

import com.unis.service.MotionCoverService;
import com.unis.util.SecurityUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.UUID;

/**
 * Motion covers (MotionCoverService): a short muted loop that plays in place
 * of a song's cover art while the song plays.
 *
 *   POST   /api/v1/media/song/{songId}/motion   multipart: file, start (seconds), smooth (true|false)
 *   DELETE /api/v1/media/song/{songId}/motion
 *
 * Only the song's artist (or a team member acting for them, TeamActAsFilter)
 * or an admin. Errors come back as {"error": "<plain words for the artist>"}.
 */
@RestController
@RequestMapping("/api/v1/media/song/{songId}/motion")
public class MotionCoverController {

    private static final Logger log = LoggerFactory.getLogger(MotionCoverController.class);

    private final MotionCoverService motionCoverService;

    public MotionCoverController(MotionCoverService motionCoverService) {
        this.motionCoverService = motionCoverService;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> attach(@PathVariable UUID songId,
                                    @RequestPart("file") MultipartFile file,
                                    @RequestParam(value = "start", defaultValue = "0") double start,
                                    @RequestParam(value = "smooth", defaultValue = "true") boolean smooth) {
        try {
            UUID me = SecurityUtils.getAuthenticatedUserId();
            MotionCoverService.Result r = motionCoverService.attach(songId, me, isAdmin(), file, start, smooth);
            return ResponseEntity.ok(r.toMap());
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(Map.of("error", String.valueOf(e.getReason())));
        } catch (Exception e) {
            log.error("[MotionCover] action=attach status=error song={} err={}", songId, e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "Something went wrong adding the motion cover. Try again."));
        }
    }

    @DeleteMapping
    public ResponseEntity<?> remove(@PathVariable UUID songId) {
        try {
            UUID me = SecurityUtils.getAuthenticatedUserId();
            motionCoverService.remove(songId, me, isAdmin());
            return ResponseEntity.ok(Map.of("removed", true));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(Map.of("error", String.valueOf(e.getReason())));
        } catch (Exception e) {
            log.error("[MotionCover] action=remove status=error song={} err={}", songId, e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "Something went wrong removing the motion cover. Try again."));
        }
    }

    private static boolean isAdmin() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }
}
