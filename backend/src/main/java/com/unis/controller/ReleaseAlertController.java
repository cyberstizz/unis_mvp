package com.unis.controller;

import com.unis.entity.User;
import com.unis.repository.UserRepository;
import com.unis.service.ReleaseAlertService;
import com.unis.service.mail.EmailSettingsPage;
import com.unis.service.mail.EmailTheme;
import com.unis.util.SecurityUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Release alerts (see ReleaseAlertService).
 *
 *   GET  /api/v1/release-alerts                 the New releases list (90 days)
 *   GET  /api/v1/release-alerts/summary         unseen count + the newest three, for the Messages row and badges
 *   POST /api/v1/release-alerts/seen            mark everything seen
 *   GET  /api/v1/release-alerts/settings        { inApp, email }
 *   PUT  /api/v1/release-alerts/settings        { inApp?, email? }
 *   GET  /api/v1/release-alerts/follows         followed artists with their bell
 *   GET  /api/v1/release-alerts/follow/{id}     { following, level }
 *   PUT  /api/v1/release-alerts/follow/{id}     { level: ALL | MAJOR | OFF }
 *   GET  /api/v1/release-alerts/reach           the artist's latest alert (dashboard; managers too)
 *   GET  /api/v1/release-alerts/unsubscribe     page with a button (public; the token is the key)
 *   POST /api/v1/release-alerts/unsubscribe     turns release emails off (public; RFC 8058 one-click)
 */
@RestController
@RequestMapping("/api/v1/release-alerts")
public class ReleaseAlertController {

    private final ReleaseAlertService alerts;
    private final UserRepository users;

    /** The web app: the unsubscribe page's logo comes from it. */
    @Value("${unis.app-base-url:${app.frontend.url:https://unismusic.com}}")
    private String appBaseUrl;

    public ReleaseAlertController(ReleaseAlertService alerts, UserRepository users) {
        this.alerts = alerts;
        this.users = users;
    }

    @GetMapping
    public ResponseEntity<List<ReleaseAlertService.Item>> list() {
        return ResponseEntity.ok(alerts.list(SecurityUtils.getAuthenticatedUserId()));
    }

    @GetMapping("/summary")
    public ResponseEntity<ReleaseAlertService.Summary> summary() {
        return ResponseEntity.ok(alerts.summary(SecurityUtils.getAuthenticatedUserId()));
    }

    @PostMapping("/seen")
    public ResponseEntity<Void> seen() {
        alerts.markSeen(SecurityUtils.getAuthenticatedUserId());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/settings")
    public ResponseEntity<ReleaseAlertService.Settings> settings() {
        return ResponseEntity.ok(alerts.settings(SecurityUtils.getAuthenticatedUserId()));
    }

    @PutMapping("/settings")
    public ResponseEntity<ReleaseAlertService.Settings> updateSettings(@RequestBody Map<String, Boolean> body) {
        return ResponseEntity.ok(alerts.updateSettings(SecurityUtils.getAuthenticatedUserId(),
            body.get("inApp"), body.get("email")));
    }

    @GetMapping("/follows")
    public ResponseEntity<List<ReleaseAlertService.FollowedArtist>> follows() {
        return ResponseEntity.ok(alerts.followed(SecurityUtils.getAuthenticatedUserId()));
    }

    @GetMapping("/follow/{artistId}")
    public ResponseEntity<Map<String, Object>> level(@PathVariable UUID artistId) {
        String level = alerts.level(SecurityUtils.getAuthenticatedUserId(), artistId);
        Map<String, Object> out = new HashMap<>();
        out.put("following", level != null);
        out.put("level", level);
        return ResponseEntity.ok(out);
    }

    @PutMapping("/follow/{artistId}")
    public ResponseEntity<Map<String, Object>> setLevel(@PathVariable UUID artistId, @RequestBody Map<String, String> body) {
        String level = alerts.setLevel(SecurityUtils.getAuthenticatedUserId(), artistId, body.get("level"));
        return ResponseEntity.ok(Map.of("following", true, "level", level));
    }

    @GetMapping("/reach")
    public ResponseEntity<ReleaseAlertService.Reach> reach() {
        ReleaseAlertService.Reach r = alerts.latestForArtist(SecurityUtils.getAuthenticatedUserId());
        return r == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(r);
    }

    // ── Email unsubscribe (release emails only) ─────────────────────────────
    // GET shows a button and changes nothing (mail scanners open every link);
    // POST unsubscribes. Both permitAll in SecurityConfig.

    @GetMapping("/unsubscribe")
    public ResponseEntity<String> unsubscribePage(@RequestParam("token") UUID token) {
        return page(EmailSettingsPage.html(appBaseUrl, themeFor(token), "Stop release emails?",
            "You'll stop getting emails when artists you follow drop new music. You'll still see it in Unis, and you can turn the emails back on in Settings.",
            "Stop release emails", "Keep my emails", appHome(), false));
    }

    @PostMapping("/unsubscribe")
    public ResponseEntity<String> unsubscribe(@RequestParam("token") UUID token) {
        EmailTheme theme = themeFor(token);
        boolean ok = alerts.unsubscribeByToken(token);
        return page(ok
            ? EmailSettingsPage.html(appBaseUrl, theme, "Release emails are off",
                "You won't get emails about new music anymore. Changed your mind? Turn them back on in Settings.",
                null, "Open Unis", appHome(), true)
            : EmailSettingsPage.html(appBaseUrl, theme, "This link doesn't work",
                "This unsubscribe link is invalid. You can turn release emails off in Settings instead.",
                null, "Open Unis", appHome(), false));
    }

    /** The reader's theme, from the token in their link; Unis blue when it matches nobody. */
    private EmailTheme themeFor(UUID token) {
        return EmailTheme.of(users.findByUnsubscribeToken(token).map(User::getThemePreference).orElse(null));
    }

    private String appHome() {
        return (appBaseUrl == null ? "" : appBaseUrl.replaceAll("/+$", "")) + "/";
    }

    private ResponseEntity<String> page(String body) {
        return ResponseEntity.ok()
            .header("Content-Type", "text/html; charset=UTF-8")
            .header("Content-Security-Policy", EmailSettingsPage.contentSecurityPolicy(appBaseUrl))
            .header("Cache-Control", "no-store")
            .header("Referrer-Policy", "no-referrer")
            .body(body);
    }
}
