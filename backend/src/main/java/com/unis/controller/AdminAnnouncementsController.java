package com.unis.controller;

import com.unis.service.AwardCardService;
import com.unis.service.SocialDraftService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Admin → Announcements. Admin and super admin (the /api/v1/admin/** rule).
 *
 *   GET  /api/v1/admin/announcements?date=YYYY-MM-DD
 *        every winner card for awards whose period ended that day (default:
 *        yesterday in Harlem), with a ready-written caption, whether the
 *        winner allows announcing, and what the Buffer job did with it.
 *        "social" says whether the Buffer job is on and in which mode.
 *
 *   POST /api/v1/admin/announcements/{awardId}/buffer
 *        sends one award to Buffer again, as its own post.
 */
@RestController
@RequestMapping("/api/v1/admin/announcements")
public class AdminAnnouncementsController {

    private final AwardCardService cards;
    private final SocialDraftService drafts;

    public AdminAnnouncementsController(AwardCardService cards, SocialDraftService drafts) {
        this.cards = cards;
        this.drafts = drafts;
    }

    @GetMapping
    public ResponseEntity<?> list(@RequestParam(required = false) String date) {
        LocalDate day;
        try {
            day = date == null || date.isBlank() ? AwardCardService.yesterday() : LocalDate.parse(date);
        } catch (DateTimeParseException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "Use a date like 2026-11-21."));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("date", day.toString());
        body.put("social", Map.of("active", drafts.isActive()));
        body.put("cards", cards.announcements(day));
        return ResponseEntity.ok(body);
    }

    @PostMapping("/{awardId}/buffer")
    public ResponseEntity<?> sendToBuffer(@PathVariable UUID awardId) {
        Map<String, Object> result = drafts.resend(awardId);
        return Boolean.TRUE.equals(result.get("ok"))
                ? ResponseEntity.ok(result)
                : ResponseEntity.unprocessableEntity().body(result);
    }
}
