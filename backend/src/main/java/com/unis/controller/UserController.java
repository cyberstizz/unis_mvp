package com.unis.controller;

import com.unis.dto.UserDto;
import com.unis.dto.ProfileSummaryDto;
import com.unis.util.SecurityUtils;
import com.unis.dto.RegisterResponse;
import com.unis.service.EmailVerificationService;
import com.unis.service.SignupUploadService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import lombok.extern.slf4j.Slf4j;
import com.unis.entity.User;
import com.unis.entity.User.Role;
import com.unis.repository.JurisdictionRepository;
import com.unis.repository.GenreRepository;
import com.unis.repository.UserRepository;
import com.unis.repository.SongRepository;
import com.unis.repository.FollowRepository;
import com.unis.entity.Genre;
import com.unis.entity.Jurisdiction;
import com.unis.entity.Song;
import com.unis.service.UserService;
import com.unis.service.FileStorageService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import jakarta.servlet.http.HttpServletRequest;




import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.Map;
import java.util.HashMap;
import java.io.IOException;


@RestController
@RequestMapping("/api/v1/users")
public class UserController {
    @Autowired
    private UserService userService;

    @Autowired
    private FileStorageService fileStorageService;

    @Autowired
    private JurisdictionRepository jurisdictionRepository;

    @Autowired
    private GenreRepository genreRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private SongRepository songRepository;

    @Autowired
    private FollowRepository followRepository;

    @Autowired private EmailVerificationService emailVerificationService;

    @Autowired private SignupUploadService signupUploadService;

    @Autowired private com.unis.service.SessionService sessionService;

    @Autowired private com.unis.config.JwtUtil jwtUtil;

    @Autowired private com.unis.service.ReferralCodeService referralCodeService;


    private static final Logger log = LoggerFactory.getLogger(UserController.class);

    /**
     * GET /api/v1/users/profile-summary/{userId}
     *
     * Consolidated payload for the user's own profile page. Replaces 5–6
     * separate round trips with a single request and a single cache key.
     *
     * Authorization: caller must be the user themselves. This is enforced
     * here in the controller — never trust the client to send the right userId.
     */
    
    @GetMapping("/profile-summary/{userId}")
    public ResponseEntity<?> getProfileSummary(@PathVariable UUID userId) {
        UUID authenticatedUserId;
        try {
            authenticatedUserId = SecurityUtils.getAuthenticatedUserId();
        } catch (Exception e) {
            log.warn("[ProfileSummary] action=auth_resolve status=fail err={}", e.getMessage());
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(Map.of("error", "Not authenticated"));
        }
    
        if (!authenticatedUserId.equals(userId)) {
            log.warn("[ProfileSummary] action=ownership_check status=fail authUser={} pathUser={}",
                authenticatedUserId, userId);
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", "You can only fetch your own profile summary"));
        }
    
        try {
            ProfileSummaryDto summary = userService.getProfileSummary(userId);
            return ResponseEntity.ok(summary);
        } catch (RuntimeException e) {
            log.error("[ProfileSummary] action=fetch status=fail userId={} err={}",
                userId, e.getMessage());
            // Distinguish 404 (user not found / deleted) from 500 (other failures)
            if (e.getMessage() != null &&
                (e.getMessage().contains("not found") || e.getMessage().contains("deleted"))) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "Profile not found"));
            }
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "Failed to load profile summary"));
        }
    }



    // POST /api/v1/users/register
    @PostMapping("/register")
    public ResponseEntity<RegisterResponse> register(@RequestBody UserDto dto) {   // ★ return type changed
        if (dto.getPassword() == null || dto.getPassword().length() < 8) {
            throw new org.springframework.web.server.ResponseStatusException(
                HttpStatus.BAD_REQUEST, "Password must be at least 8 characters.");
        }
        User user = User.builder()
            .username(dto.getUsername())
            .email(dto.getEmail())
            .passwordHash(dto.getPassword())
            .role(User.Role.valueOf(dto.getRole()))
            .bio(dto.getBio())
            .photoUrl(dto.getPhotoUrl())
            .gender(dto.getGender())                    // ★ persist gender
            .themePreference(dto.getThemePreference())  // ★ honor chosen theme
            .build();

        user.setDateOfBirth(dto.getDateOfBirth());

        // Campaign code from the link the person arrived on; signup source is
        // decided in UserService.register (referral > waitlist > campaign).
        String campaign = dto.getSignupCampaign();
        if (campaign != null) {
            campaign = campaign.trim().replaceAll("[^A-Za-z0-9_.-]", "");
            user.setSignupCampaign(campaign.isEmpty() ? null : campaign.substring(0, Math.min(80, campaign.length())));
        }

        if (dto.getJurisdictionId() == null) {
            throw new RuntimeException("Please choose your area.");
        }
        Jurisdiction jurisdiction = jurisdictionRepository.findById(dto.getJurisdictionId())
            .orElseThrow(() -> new RuntimeException("Jurisdiction not found"));
        // Only an open area with no areas inside it (Uptown or Downtown Harlem
        // today). Everyone else joins as a visitor through the waitlist form.
        userService.requireOpenSignupArea(jurisdiction);
        user.setJurisdiction(jurisdiction);
        // The honesty check on the sign-up's "Your Hood" step. Recorded when
        // sent; not required, so an app build without the check still works.
        if (Boolean.TRUE.equals(dto.getHomeAttested())) {
            user.setHomeAttestedAt(java.time.LocalDateTime.now());
        }

        if (dto.getGenreId() != null) {
            Genre genre = genreRepository.findById(dto.getGenreId())
                .orElseThrow(() -> new RuntimeException("Genre not found"));
            user.setGenre(genre);
        }

        User registered = userService.register(user, dto.getSupportedArtistId(), dto.getReferralCode());

        // ★ account exists but is unverified — email them the confirmation link
        emailVerificationService.sendVerification(registered);

        // ★ artists get a one-shot token to upload their debut song without logging in
        String signupToken = "artist".equalsIgnoreCase(dto.getRole())
            ? signupUploadService.issue(registered)
            : null;

        return ResponseEntity.ok(RegisterResponse.builder()
            .userId(registered.getUserId())
            .role(registered.getRole().toString())
            .signupToken(signupToken)
            .emailVerificationSent(true)
            .referralCode(registered.getReferralCode())
            .build());
    }


    // GET /api/v1/users/profile/{id} (page 6 dashboard)
    @GetMapping("/profile/{userId}")
    public ResponseEntity<User> getProfile(@PathVariable UUID userId) {
        Optional<User> optUser = userRepository.findByIdWithAssociations(userId);
        // A deleted account has no public profile; its name only appears in history.
        if (optUser.isEmpty() || optUser.get().getDeletedAt() != null) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(optUser.get());
    }

    // PUT /api/v1/users/profile/{id}/photo (edit photo)
    // C4 FIX: Ownership check — only the authenticated user can update their own photo
    @PutMapping("/profile/{userId}/photo")
    public ResponseEntity<?> updatePhoto(@PathVariable UUID userId, @RequestBody UserDto dto) {
        UUID authenticatedUserId = SecurityUtils.getAuthenticatedUserId();
        if (!authenticatedUserId.equals(userId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body("You can only update your own profile");
        }
        User updated = userService.updatePhoto(userId, dto.getPhotoUrl());
        return ResponseEntity.ok(updated);
    }

    // PUT /api/v1/users/profile/{id}/bio (edit bio)
    // C4 FIX: Ownership check
    @PutMapping("/profile/{userId}/bio")
    public ResponseEntity<?> updateBio(@PathVariable UUID userId, @RequestBody UserDto dto) {
        UUID authenticatedUserId = SecurityUtils.getAuthenticatedUserId();
        if (!authenticatedUserId.equals(userId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body("You can only update your own profile");
        }
        User updated = userService.updateBio(userId, dto.getBio());
        return ResponseEntity.ok(updated);
    }

    // PUT /api/v1/users/profile/{id} (update social media URLs)
    // C4 FIX: Ownership check
    @PutMapping("/profile/{userId}")
    public ResponseEntity<?> updateSocialMedia(
            @PathVariable UUID userId,
            @RequestBody Map<String, String> payload) {

        UUID authenticatedUserId = SecurityUtils.getAuthenticatedUserId();
        if (!authenticatedUserId.equals(userId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", "You can only update your own profile"));
        }

        try {
            userService.updateSocialLinks(userId, payload);
            return ResponseEntity.ok(Map.of("message", "Social media updated successfully"));
        } catch (RuntimeException e) {
            log.warn("[SocialLinks] action=update userId={} status=fail err={}", userId, e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", e.getMessage()));
        }
    }

    // PUT /api/v1/users/profile/{id}/password (update password)
    // C4 FIX: Ownership check
    @PutMapping("/profile/{userId}/password")
    public ResponseEntity<?> updatePassword(@PathVariable UUID userId, @RequestBody UserDto dto) {
        UUID authenticatedUserId = SecurityUtils.getAuthenticatedUserId();
        if (!authenticatedUserId.equals(userId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body("You can only update your own profile");
        }
        User updated = userService.updatePassword(userId, dto.getOldPassword(), dto.getNewPassword());

        // A new password signs the account out everywhere (a stolen session
        // dies with the old password). This device gets a fresh session so the
        // person isn't bounced to the sign-in page; the apps store "token".
        sessionService.endAllSessions(userId);
        boolean staffSession = SecurityContextHolder.getContext().getAuthentication() != null
                && !SecurityContextHolder.getContext().getAuthentication().getAuthorities().isEmpty();
        String token = jwtUtil.generateToken(updated.getEmail(), userId.toString(),
                updated.getRole().toString(), staffSession);

        Map<String, Object> body = new HashMap<>();
        body.put("message", "Password changed. You've been signed out on your other devices.");
        body.put("token", token);
        return ResponseEntity.ok(body);
    }

    // PATCH /api/v1/users/{userId}/preferences (AccountSettings toggles)
    // Ownership check + whitelist enforced in service. Must be authenticated.
    @PatchMapping("/{userId}/preferences")
    public ResponseEntity<?> updatePreferences(
            @PathVariable UUID userId,
            @RequestBody Map<String, Boolean> updates) {

        UUID authenticatedUserId;
        try {
            authenticatedUserId = SecurityUtils.getAuthenticatedUserId();
        } catch (Exception e) {
            log.warn("[Preferences] action=auth_resolve status=fail err={}", e.getMessage());
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(Map.of("error", "Not authenticated"));
        }

        if (!authenticatedUserId.equals(userId)) {
            log.warn("[Preferences] action=ownership_check status=fail authUser={} pathUser={}",
                authenticatedUserId, userId);
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", "You can only update your own preferences"));
        }

        try {
            ProfileSummaryDto.Settings updated = userService.updatePreferences(userId, updates);
            return ResponseEntity.ok(updated);
        } catch (RuntimeException e) {
            log.error("[Preferences] action=update status=fail userId={} err={}", userId, e.getMessage());
            if (e.getMessage() != null && e.getMessage().contains("not found")) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "User not found"));
            }
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "Failed to update preferences"));
        }
    }

    // ── Email unsubscribe ────────────────────────────────────────────────────
    // PUBLIC: reached from an email with no session; the unguessable token is
    // the authorization. Both routes are permitAll in SecurityConfig.
    //
    // GET  /api/v1/users/unsubscribe?token=...  → a page with an "Unsubscribe"
    //      button. It changes nothing: email security scanners (Outlook,
    //      Gmail, company filters) open every link in a message, and a GET that
    //      unsubscribed would sign people out of emails they never opened.
    // POST /api/v1/users/unsubscribe?token=...  → actually unsubscribes. Sent
    //      by that button, and by Gmail/Yahoo/Apple Mail's own "Unsubscribe"
    //      button (RFC 8058 one-click: body "List-Unsubscribe=One-Click").
    @GetMapping("/unsubscribe")
    public ResponseEntity<String> unsubscribePage(@RequestParam("token") UUID token) {
        // The form posts back to this same address (token included); nothing
        // from the request is written into the page.
        String body = unsubscribeHtml(
            "Unsubscribe from Unis emails?",
            "You'll stop getting the Sunday email and other Unis updates. You can turn them back on any time in Settings.",
            "<form method=\"post\">"
                + "<input type=\"hidden\" name=\"List-Unsubscribe\" value=\"One-Click\">"
                + "<button type=\"submit\">Unsubscribe</button>"
                + "</form>");
        return htmlPage(body);
    }

    @PostMapping("/unsubscribe")
    public ResponseEntity<String> unsubscribe(@RequestParam("token") UUID token) {
        boolean ok = userService.unsubscribeByToken(token);
        String body = ok
            ? unsubscribeHtml("You're unsubscribed",
                "You won't get Unis emails anymore. Changed your mind? Turn them back on in Settings.", "")
            : unsubscribeHtml("This link doesn't work",
                "This unsubscribe link is invalid. You can turn emails off in Settings instead.", "");
        return htmlPage(body);
    }

    private static ResponseEntity<String> htmlPage(String body) {
        return ResponseEntity.ok()
            .header("Content-Type", "text/html; charset=UTF-8")
            // A plain page: no scripts at all, the form may only post back here,
            // and no other site may frame it.
            .header("Content-Security-Policy",
                "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'")
            .header("Cache-Control", "no-store")
            .header("Referrer-Policy", "no-referrer")
            .body(body);
    }

    private static String unsubscribeHtml(String title, String text, String action) {
        return "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
            + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
            + "<meta name=\"robots\" content=\"noindex\">"
            + "<title>Unis email settings</title>"
            + "<style>"
            + "body{margin:0;background:#0b0d12;color:#f4f6fb;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif;}"
            + "main{max-width:440px;margin:0 auto;padding:64px 24px;text-align:center;}"
            + ".mark{font-weight:800;letter-spacing:.18em;font-size:14px;color:#6b8aff;margin:0 0 28px;}"
            + "h1{font-size:22px;margin:0 0 12px;}"
            + "p{color:#9aa3b2;font-size:15px;line-height:1.5;margin:0 0 28px;}"
            + "button{font:inherit;font-weight:700;font-size:15px;color:#fff;background:#2952cc;border:0;border-radius:10px;padding:13px 28px;cursor:pointer;}"
            + "</style></head><body><main>"
            + "<p class=\"mark\">UNIS</p>"
            + "<h1>" + title + "</h1>"
            + "<p>" + text + "</p>"
            + action
            + "</main></body></html>";
    }

    // GET /api/v1/users/artist/{id} (page 10 artist page)
    @GetMapping("/artist/{artistId}")
    public ResponseEntity<User> getArtistProfile(@PathVariable UUID artistId) {
        User artist = userService.getArtistProfile(artistId);
        return ResponseEntity.ok(artist);
    }

    @GetMapping("/artist/top")
    public ResponseEntity<List<User>> getTopArtists(@RequestParam UUID jurisdictionId, @RequestParam(defaultValue = "5") int limit) {
        List<User> tops = userService.getTopArtistsByJurisdiction(jurisdictionId, limit);
        return ResponseEntity.ok(tops);
    }

    @GetMapping("/{userId}/default-song")
    public ResponseEntity<Song> getDefaultSong(@PathVariable UUID userId) {
        Optional<User> optUser = userRepository.findById(userId);
        if (optUser.isEmpty() || optUser.get().getDefaultSongId() == null) return ResponseEntity.notFound().build();
        Optional<Song> optSong = songRepository.findById(optUser.get().getDefaultSongId());
        return optSong.map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    // GET /api/v1/users/me/deletion-check
    // What the delete-account wizard shows first: the balance, whether a payout
    // is still processing, and whether deleting is blocked or needs the
    // "I give up my $X.XX" confirmation.
    @GetMapping("/me/deletion-check")
    public ResponseEntity<?> getDeletionCheck() {
        UUID userId;
        try {
            userId = SecurityUtils.getAuthenticatedUserId();
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Not authenticated"));
        }
        return ResponseEntity.ok(userService.getDeletionCheck(userId));
    }

    // DELETE /api/v1/users/me?forfeitBalance=true
    // forfeitBalance is required only when the user has a balance under $50
    // (they ticked "I give up my $X.XX"). At $50 or more they must cash out
    // first; while a payout is processing, deletion waits (409 with a code).
    @DeleteMapping("/me")
    public ResponseEntity<Map<String, Object>> deleteMyAccount(
            @RequestParam(defaultValue = "false") boolean forfeitBalance) {
        UUID userId;
        try {
            userId = SecurityUtils.getAuthenticatedUserId();
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Not authenticated"));
        }

        try {
            userService.deleteAccount(userId, forfeitBalance);
            sessionService.endAllSessions(userId);

            Map<String, Object> response = new HashMap<>();
            response.put("message", "Account deleted successfully");
            return ResponseEntity.ok(response);

        } catch (UserService.AccountDeletionBlockedException e) {
            log.info("[AccountDelete] refused userId={} code={}", userId, e.getCode());
            Map<String, Object> body = new HashMap<>();
            body.put("error", e.getMessage());
            body.put("code", e.getCode());
            if (e.getAvailableBalance() != null) {
                body.put("availableBalance", e.getAvailableBalance());
            }
            return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
        } catch (Exception e) {
            log.error("Failed to delete user {}", userId, e);
            Map<String, Object> errorResponse = new HashMap<>();
            errorResponse.put("error", "We couldn't delete your account. Nothing was changed — please try again.");
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(errorResponse);
        }
    }

    // Public: the sign-up's "Back an artist" step calls this before an account
    // exists. It used to return whole User records (email, gender, birthday and
    // more for every artist); now it sends only what an artist's public page
    // already shows: id, name, photo, area and which song to preview.
    @GetMapping("/artists/active")
    public ResponseEntity<List<Map<String, Object>>> getActiveArtists() {
        List<User> artists = userRepository.findByRoleOrderByScoreDesc(User.Role.artist);
        List<Map<String, Object>> out = new java.util.ArrayList<>(artists.size());
        for (User a : artists) {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("userId", a.getUserId());
            m.put("username", a.getUsername());
            m.put("photoUrl", a.getPhotoUrl());
            m.put("defaultSongId", a.getDefaultSongId());
            if (a.getJurisdiction() != null) {
                Map<String, Object> j = new java.util.LinkedHashMap<>();
                j.put("jurisdictionId", a.getJurisdiction().getJurisdictionId());
                j.put("name", a.getJurisdiction().getName());
                m.put("jurisdiction", j);
            } else {
                m.put("jurisdiction", null);
            }
            out.add(m);
        }
        return ResponseEntity.ok(out);
    }

    // CreateAccountWizard photo upload (anonymous allowed — the account doesn't
    // exist yet). Because anyone can call it, it only takes images of 10 MB or
    // less, and RateLimitFilter caps it per IP.
    @PatchMapping("/profile/photo")
    public ResponseEntity<Map<String, String>> uploadSignupPhoto(
            HttpServletRequest request,
            @RequestParam("photo") MultipartFile file) throws IOException {

        com.unis.service.UploadValidator.require(file, com.unis.service.UploadValidator.Kind.IMAGE, 10L * 1024 * 1024);
        String photoUrl = fileStorageService.storeFile(file);

        Map<String, String> response = new HashMap<>();
        response.put("photoUrl", photoUrl);
        return ResponseEntity.ok(response);
    }

    // PATCH /api/v1/users/profile — already uses Authentication correctly, no C4/C6 change needed
    @PatchMapping("/profile")
    public ResponseEntity<Map<String, String>> updateProfile(
        Authentication auth,
        @RequestParam(value = "photo", required = false) MultipartFile photo,
        @RequestParam(value = "bio", required = false) String bio) throws IOException {

        String email = auth.getName();
        User user = userRepository.findByEmail(email)
            .orElseThrow(() -> new RuntimeException("User not found"));

        UUID userId = user.getUserId();

        Map<String, String> response = new HashMap<>();

        if (photo != null && !photo.isEmpty()) {
            String photoUrl = fileStorageService.storeFile(photo);
            userService.updatePhoto(userId, photoUrl);
            response.put("photoUrl", photoUrl);
        }

        if (bio != null && !bio.isBlank()) {
            userService.updateBio(userId, bio.trim());
            response.put("bio", bio.trim());
        }

        response.put("message", "Profile updated successfully");
        return ResponseEntity.ok(response);
    }

    @PatchMapping("/default-song")
    public ResponseEntity<Map<String, String>> setDefaultSong(
        Authentication auth,
        @RequestBody Map<String, UUID> payload) {

        String email = auth.getName();
        User user = userRepository.findByEmail(email)
            .orElseThrow(() -> new RuntimeException("User not found"));

        UUID songId = payload.get("defaultSongId");
        userService.updateDefaultSong(user.getUserId(), songId);

        return ResponseEntity.ok(Map.of("message", "Default song set"));
    }


    @GetMapping("/referral-code/{userId}")
    public ResponseEntity<Map<String, String>> getReferralCode(@PathVariable UUID userId) {
        try {
            User user = userService.getProfile(userId);

            Map<String, String> response = new HashMap<>();
            response.put("username", user.getUsername());
            response.put("referralCode", user.getReferralCode());

            return ResponseEntity.ok(response);

        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
    }

    @GetMapping("/validate-referral/{code}")
    public ResponseEntity<Map<String, Object>> validateReferralCode(@PathVariable String code) {
        Map<String, Object> response = new HashMap<>();

        try {
            // A member's own code or an active short code (HARLEM), any case.
            // Deleted accounts and switched-off short codes refer nobody.
            Optional<com.unis.service.ReferralCodeService.Resolved> resolved = referralCodeService.resolve(code);

            if (resolved.isPresent()) {
                User referrer = resolved.get().owner();
                response.put("valid", true);
                response.put("referrerUsername", referrer.getUsername());
                response.put("referrerId", referrer.getUserId());
                response.put("code", resolved.get().code());
                return ResponseEntity.ok(response);
            }

            // A waitlist code (UNIS-AB12CD). If its owner is still waiting, they
            // get the credit the day they make an account.
            Optional<com.unis.service.ReferralCodeService.Holder> waiting = referralCodeService.lookup(code, null);
            if (waiting.isPresent()) {
                response.put("valid", true);
                response.put("referrerUsername", waiting.get().username());
                response.put("referrerId", null);
                response.put("code", waiting.get().code());
                return ResponseEntity.ok(response);
            }

            response.put("valid", false);
            response.put("message", "Invalid referral code");
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            response.put("valid", false);
            response.put("message", "Error validating code");
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(response);
        }
    }

    @GetMapping("/check-email")
    public ResponseEntity<Map<String, Object>> checkEmailAvailability(@RequestParam String email) {
        Map<String, Object> response = new HashMap<>();

        try {
            boolean exists = userRepository.existsByEmail(email);
            response.put("available", !exists);
            response.put("email", email);

            if (exists) {
                response.put("message", "Email already registered");
            }

            return ResponseEntity.ok(response);
        } catch (Exception e) {
            response.put("available", false);
            response.put("message", "Error checking email");
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(response);
        }
    }

    @GetMapping("/check-username")
    public ResponseEntity<Map<String, Object>> checkUsernameAvailability(
            @RequestParam String username,
            @RequestParam(required = false) String email) {
        Map<String, Object> response = new HashMap<>();

        try {
            // Reserved forever, any capitalization, including deleted accounts
            // and the waitlist (see UserService.isUsernameTaken).
            boolean exists = userService.isUsernameTaken(username, email);
            response.put("available", !exists);
            response.put("username", username);

            if (exists) {
                response.put("message", "Username already taken");
            }

            return ResponseEntity.ok(response);
        } catch (Exception e) {
            response.put("available", false);
            response.put("message", "Error checking username");
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(response);
        }
    }

    @GetMapping("/artists/with-preview")
    public ResponseEntity<List<Map<String, Object>>> getArtistsWithPreview(
            @RequestParam(required = false) UUID jurisdictionId) {

        try {
            List<User> artists;

            if (jurisdictionId != null) {
                artists = userRepository.findByRoleAndJurisdiction(
                    User.Role.artist,
                    jurisdictionId
                );
            } else {
                artists = userRepository.findByRoleOrderByScoreDesc(User.Role.artist);
            }

            List<Map<String, Object>> result = artists.stream().map(artist -> {
                Map<String, Object> artistData = new HashMap<>();
                artistData.put("userId", artist.getUserId());
                artistData.put("username", artist.getUsername());
                artistData.put("photoUrl", artist.getPhotoUrl());
                artistData.put("bio", artist.getBio());
                artistData.put("score", artist.getScore());
                artistData.put("defaultSongId", artist.getDefaultSongId());

                if (artist.getJurisdiction() != null) {
                    Map<String, Object> jurisdiction = new HashMap<>();
                    jurisdiction.put("jurisdictionId", artist.getJurisdiction().getJurisdictionId());
                    jurisdiction.put("name", artist.getJurisdiction().getName());
                    artistData.put("jurisdiction", jurisdiction);
                }

                if (artist.getDefaultSongId() != null) {
                    songRepository.findById(artist.getDefaultSongId()).ifPresent(song -> {
                        Map<String, Object> songData = new HashMap<>();
                        songData.put("songId", song.getSongId());
                        songData.put("title", song.getTitle());
                        songData.put("fileUrl", song.getFileUrl());
                        songData.put("artworkUrl", song.getArtworkUrl());
                        songData.put("duration", song.getDuration());
                        artistData.put("defaultSong", songData);
                    });
                }

                return artistData;
            }).collect(Collectors.toList());

            return ResponseEntity.ok(result);

        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(List.of());
        }
    }

    @GetMapping("/{userId}/supporters/count")
    public ResponseEntity<Map<String, Long>> getSupportersCount(@PathVariable UUID userId) {
        long count = userRepository.countBySupportedArtistId(userId);
        return ResponseEntity.ok(Map.of("count", count));
    }

    @GetMapping("/{userId}/followers/count")
    public ResponseEntity<Map<String, Long>> getFollowersCount(@PathVariable UUID userId) {
        long count = followRepository.countByFollowed_UserId(userId);
        return ResponseEntity.ok(Map.of("count", count));
    }

    @PostMapping("/{artistId}/follow")
    public ResponseEntity<Void> followUser(@PathVariable UUID artistId, Authentication auth) {
        String email = auth.getName();
        User currentUser = userRepository.findByEmail(email)
            .orElseThrow(() -> new RuntimeException("User not found"));

        if (currentUser.getUserId().equals(artistId)) {
            return ResponseEntity.badRequest().build();
        }

        if (!followRepository.existsByFollower_UserIdAndFollowed_UserId(currentUser.getUserId(), artistId)) {
            User artistToFollow = userRepository.findById(artistId).orElse(null);
            if (artistToFollow == null || artistToFollow.getDeletedAt() != null) {
                return ResponseEntity.notFound().build();
            }

            com.unis.entity.Follow follow = com.unis.entity.Follow.builder()
                .follower(currentUser)
                .followed(artistToFollow)
                .build();

            followRepository.save(follow);
        }
        return ResponseEntity.ok().build();
    }

    @DeleteMapping("/{artistId}/follow")
    @jakarta.transaction.Transactional
    public ResponseEntity<Void> unfollowUser(@PathVariable UUID artistId, Authentication auth) {
        String email = auth.getName();
        User currentUser = userRepository.findByEmail(email)
            .orElseThrow(() -> new RuntimeException("User not found"));

        followRepository.deleteByFollower_UserIdAndFollowed_UserId(currentUser.getUserId(), artistId);
        return ResponseEntity.ok().build();
    }

    @GetMapping("/{artistId}/is-following")
    public ResponseEntity<Map<String, Boolean>> isFollowing(@PathVariable UUID artistId, Authentication auth) {
        String email = auth.getName();
        User currentUser = userRepository.findByEmail(email)
            .orElseThrow(() -> new RuntimeException("User not found"));

        boolean isFollowing = followRepository.existsByFollower_UserIdAndFollowed_UserId(currentUser.getUserId(), artistId);
        return ResponseEntity.ok(Map.of("isFollowing", isFollowing));
    }

    @GetMapping("/{userId}/total-plays")
    public ResponseEntity<Map<String, Integer>> getTotalPlays(@PathVariable UUID userId) {
        try {
            int totalPlays = userService.getTotalPlaysForArtist(userId);
            return ResponseEntity.ok(Map.of("totalPlays", totalPlays));
        } catch (Exception e) {
            log.error("Failed to get total plays for artist {}: {}", userId, e.getMessage());
            return ResponseEntity.ok(Map.of("totalPlays", 0));
        }
    }

    @GetMapping("/{userId}/total-votes")
    public ResponseEntity<Map<String, Integer>> getTotalVotes(@PathVariable UUID userId) {
        try {
            int totalVotes = userService.getTotalVotesForArtist(userId);
            return ResponseEntity.ok(Map.of("totalVotes", totalVotes));
        } catch (Exception e) {
            log.error("Failed to get total votes for artist {}: {}", userId, e.getMessage());
            return ResponseEntity.ok(Map.of("totalVotes", 0));
        }
    }

    @GetMapping("/{userId}/total-likes")
    public ResponseEntity<Map<String, Integer>> getTotalLikes(@PathVariable UUID userId) {
        try {
            int totalLikes = userService.getTotalLikesForArtist(userId);
            return ResponseEntity.ok(Map.of("totalLikes", totalLikes));
        } catch (Exception e) {
            log.error("Failed to get total likes for artist {}: {}", userId, e.getMessage());
            return ResponseEntity.ok(Map.of("totalLikes", 0));
        }
    }


    // PUT /api/v1/users/{userId}/supported-artist  body: { "artistId": "<uuid>" }
@PutMapping("/{userId}/supported-artist")
public ResponseEntity<?> setSupportedArtist(
        @PathVariable UUID userId,
        @RequestBody Map<String, UUID> body) {

    UUID authedId;
    try {
        authedId = SecurityUtils.getAuthenticatedUserId();
    } catch (Exception e) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Not authenticated"));
    }
    if (!authedId.equals(userId)) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
            .body(Map.of("error", "You can only change your own supported artist"));
    }

    try {
        return ResponseEntity.ok(userService.setSupportedArtist(userId, body.get("artistId")));
    } catch (RuntimeException e) {
        log.warn("[Support] action=set status=fail userId={} err={}", userId, e.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", e.getMessage()));
    }
}

    // DELETE /api/v1/users/{userId}/supported-artist/pending  (cancel queued change)
    @DeleteMapping("/{userId}/supported-artist/pending")
    public ResponseEntity<?> cancelPendingSupportedArtist(@PathVariable UUID userId) {
        UUID authedId;
        try {
            authedId = SecurityUtils.getAuthenticatedUserId();
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Not authenticated"));
        }
        if (!authedId.equals(userId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", "You can only change your own supported artist"));
        }
        userService.cancelPendingSupportedArtist(userId);
        return ResponseEntity.ok(Map.of("status", "cancelled"));
    }

}