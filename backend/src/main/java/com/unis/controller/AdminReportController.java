package com.unis.controller;

import com.unis.service.UserReportService;
import com.unis.util.SecurityUtils;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * Admin -> Moderation -> Reports. Moderators and up (SecurityConfig).
 *
 *   GET   /api/v1/admin/reports?status=open|handled&page=0&size=20
 *         { content: [...], openCount, handledCount }
 *   PATCH /api/v1/admin/reports/{reportId}   Body: { status: "handled"|"open", note? }
 */
@RestController
@RequestMapping("/api/v1/admin/reports")
public class AdminReportController {

    private final UserReportService reports;

    public AdminReportController(UserReportService reports) {
        this.reports = reports;
    }

    @GetMapping
    public ResponseEntity<?> list(@RequestParam(defaultValue = "open") String status,
                                  @RequestParam(defaultValue = "0") int page,
                                  @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(reports.list(status, page, size));
    }

    @PatchMapping("/{reportId}")
    public ResponseEntity<?> setStatus(@PathVariable UUID reportId, @RequestBody Map<String, String> body) {
        try {
            reports.setStatus(reportId, SecurityUtils.getAuthenticatedUserId(), body.get("status"), body.get("note"));
            return ResponseEntity.ok(Map.of("success", true));
        } catch (NoSuchElementException e) {
            return ResponseEntity.notFound().build();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }
}
