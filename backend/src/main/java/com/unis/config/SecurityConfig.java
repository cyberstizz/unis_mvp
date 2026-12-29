package com.unis.config;

import com.unis.config.JwtRequestFilter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Autowired
    private JwtRequestFilter jwtRequestFilter;

    @Autowired
    private RateLimiter rateLimiter;

    // Artist teams: lets a manager work on an artist's dashboard (TeamActAsFilter).
    @Autowired
    private com.unis.service.ArtistTeamService artistTeamService;

    @Autowired
    private com.unis.repository.UserRepository userRepository;

    @Autowired
    private AuthUserCache authUserCache;

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration authenticationConfiguration) throws Exception {
        return authenticationConfiguration.getAuthenticationManager();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        // Only Unis's own sites. "https://*.netlify.app" used to be here, which
        // let ANY site hosted on Netlify (anyone can make one for free) call
        // this API from a visitor's browser. Netlify deploy previews of the
        // Unis site itself are named <something>--unisprototypetwo.netlify.app,
        // so they're allowed by the second pattern.
        configuration.addAllowedOriginPattern("https://www.unismusic.com");
        configuration.addAllowedOriginPattern("https://unismusic.com");
        configuration.addAllowedOriginPattern("https://unisprototypetwo.netlify.app");
        configuration.addAllowedOriginPattern("https://*--unisprototypetwo.netlify.app");
        // Local development.
        configuration.addAllowedOriginPattern("http://localhost:5173");
        configuration.addAllowedOriginPattern("http://localhost:3000");
        configuration.addAllowedOriginPattern("http://127.0.0.1:5173");
        configuration.addAllowedOriginPattern("http://127.0.0.1:3000");
        configuration.setAllowCredentials(true);
        configuration.addAllowedHeader("*");
        configuration.addAllowedMethod("*");
        // Browsers may reuse a CORS preflight answer this long (they cap it:
        // Chrome at 2 hours). The app is on a different origin from the API,
        // so every new URL it calls with a sign-in token is preceded by an
        // OPTIONS round trip. Without this line no max age was sent, and
        // Chrome kept each answer for only 5 seconds.
        configuration.setMaxAge(86400L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .authorizeHttpRequests(authz -> authz
                // ===== PREFLIGHT =====
                .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()

                // ===== ADMIN-ONLY — C2 + C3 =====
                .requestMatchers(HttpMethod.POST, "/api/v1/awards/recompute-all").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/v1/awards/compute").hasRole("ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/v1/awards/cron/manual").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/v1/vote/awards/compute").hasRole("ADMIN")

                // ===== ADMIN DASHBOARD ENDPOINTS =====
                .requestMatchers("/api/v1/admin/roles/**").hasRole("SUPER_ADMIN")
                .requestMatchers("/api/v1/admin/audit/**").hasRole("SUPER_ADMIN")
                .requestMatchers(HttpMethod.DELETE, "/api/v1/admin/users/**").hasRole("SUPER_ADMIN")
                .requestMatchers("/api/v1/admin/users/**").hasRole("ADMIN")
                .requestMatchers(HttpMethod.PATCH, "/api/v1/admin/dmca/**").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/v1/admin/dmca/*/takedown").hasRole("ADMIN")
                .requestMatchers(HttpMethod.DELETE, "/api/v1/admin/songs/**").hasRole("ADMIN")
                .requestMatchers(HttpMethod.DELETE, "/api/v1/admin/videos/**").hasRole("ADMIN")
                // A staff member's own role level (AdminController.getMyRole).
                .requestMatchers(HttpMethod.GET, "/api/v1/admin/my-role").hasRole("MODERATOR")
                .requestMatchers("/api/v1/admin/analytics/**").hasRole("MODERATOR")
                .requestMatchers(HttpMethod.GET, "/api/v1/admin/dmca/**").hasRole("MODERATOR")
                .requestMatchers("/api/v1/admin/comments/**").hasRole("MODERATOR")
                .requestMatchers("/api/v1/admin/reports/**").hasRole("MODERATOR")

                // ===== METRICS =====
                // Reading metrics: admins (via the catch-all below). Recomputing
                // past days or reopening a locked month: super admins only.
                .requestMatchers(HttpMethod.POST, "/api/v1/admin/metrics/rebuild").hasRole("SUPER_ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/v1/admin/metrics/close").hasRole("SUPER_ADMIN")
                // Community Share: anyone admin can look; only super admins move money
                // (closing a month, adjusting a balance).
                .requestMatchers(HttpMethod.POST, "/api/v1/admin/earnings/**").hasRole("SUPER_ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/v1/admin/earnings/tax-report").hasRole("SUPER_ADMIN")
                // Local sponsors: admins review and approve; rejecting refunds
                // the sponsor's card, so super admins only.
                .requestMatchers(HttpMethod.POST, "/api/v1/admin/sponsors/*/reject").hasRole("SUPER_ADMIN")

                // Everything else under /admin needs at least ADMIN. This catch-all
                // must come AFTER the specific rules above: Spring uses the first
                // rule that matches, and when it sat at the top it overrode them
                // all, which locked moderators out of the moderation endpoints
                // and let admins (not just super admins) manage roles, read the
                // audit log and delete accounts through the API.
                .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")

                // ===== UNIS PLUS & LOCAL SPONSORS =====
                // Stripe can't sign in; every delivery is checked by its
                // Stripe-Signature instead (StripeWebhookController).
                .requestMatchers(HttpMethod.POST, "/api/v1/stripe/webhook").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/plus/status").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/plus/checkout").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/plus/portal").authenticated()
                // Shop owners arrive from a QR code without an account.
                .requestMatchers(HttpMethod.GET, "/api/v1/sponsors/options").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/sponsors/checkout").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/sponsors/serve").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/sponsors/*/go").permitAll()

                // ===== STREET TEAM & WINNER CARDS =====
                // The street team has no login: members are known by the private
                // token in their email links (StreetTeamService). Award cards are
                // the public share pages for winners (AwardCardService).
                .requestMatchers("/api/v1/team/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/awards/*/card").permitAll()

                // ===== PLAYLIST — ADMIN =====
                .requestMatchers(HttpMethod.POST, "/api/v1/playlists/official").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/v1/playlists/official/*/sync").hasRole("ADMIN")

                // ===== PLAYLIST — AUTHENTICATED (must come BEFORE public wildcard) =====
                .requestMatchers(HttpMethod.GET, "/api/v1/playlists/mine").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/playlists/following").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/playlists/blocked-songs").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/playlists/cover").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/playlists/*/cover").authenticated()

                // ===== PLAYLIST — PUBLIC DISCOVERY =====
                .requestMatchers(HttpMethod.GET, "/api/v1/playlists/discover").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/playlists/community/*").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/playlists/place/*").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/playlists/official").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/playlists/search").permitAll()
                // Individual playlist + sub-resources (visibility enforced in service layer)
                .requestMatchers(HttpMethod.GET, "/api/v1/playlists/*/pending").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/playlists/*/activity").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/playlists/*").permitAll()
                // Feed "Charts" lens — public read-only weekly most-played chart.
                // NOTE: this line was lost once during the video-endpoint rework —
                // removing it breaks the Feed Charts view for guests. Keep it.
                .requestMatchers(HttpMethod.GET, "/api/v1/charts").permitAll()

                // Public endpoints (no auth required)
                .requestMatchers(HttpMethod.POST, "/api/v1/dmca/submit").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/activity/track").permitAll()
                // Browsers report Content-Security-Policy violations here (CspReportController)
                .requestMatchers(HttpMethod.POST, "/api/csp-report").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/auth/forgot-password").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/auth/forgot-password").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/auth/reset-password").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/auth/reset-password").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/auth/verify-email").permitAll()        // ★
                .requestMatchers(HttpMethod.GET,  "/api/auth/verify-email").permitAll()        // ★
                .requestMatchers(HttpMethod.GET, "/api/v1/users/*/awards").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/users/*/standing").permitAll()
                // Listener profile: public read; the viewer's own parts fill in when signed in.
                .requestMatchers(HttpMethod.GET, "/api/v1/users/*/listener-profile").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/auth/resend-verification").permitAll() // ★
                .requestMatchers(HttpMethod.POST, "/api/v1/media/signup-song").permitAll()     // ★
                .requestMatchers(HttpMethod.GET, "/api/v1/media/videos/recent").permitAll()

                // ===== AUTHENTICATED MUTATIONS — C1 + C6 =====
                .requestMatchers(HttpMethod.POST, "/api/v1/media/song").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/media/video").authenticated()
                .requestMatchers(HttpMethod.DELETE, "/api/v1/media/song/**").authenticated()
                .requestMatchers(HttpMethod.DELETE, "/api/v1/media/video/**").authenticated()
                .requestMatchers(HttpMethod.PATCH, "/api/v1/media/song/**").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/media/song/*/like").authenticated()
                .requestMatchers(HttpMethod.DELETE, "/api/v1/media/song/*/like").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/media/video/*/like").authenticated()
                .requestMatchers(HttpMethod.DELETE, "/api/v1/media/video/*/like").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/vote/submit").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/comments").authenticated()
                .requestMatchers(HttpMethod.PATCH, "/api/v1/comments/**").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/earnings/track-view").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/earnings/my-summary").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/earnings/my-referrals").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/earnings/my-history").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/artist-analytics/**").authenticated()   // ← add this line

                // ===== AUTHENTICATED PROFILE MUTATIONS — C4 =====
                .requestMatchers(HttpMethod.PUT, "/api/v1/users/profile/*/photo").authenticated()
                .requestMatchers(HttpMethod.PUT, "/api/v1/users/profile/*/bio").authenticated()
                .requestMatchers(HttpMethod.PUT, "/api/v1/users/profile/*/name").authenticated()
                .requestMatchers(HttpMethod.PUT, "/api/v1/users/profile/*/password").authenticated()
                .requestMatchers(HttpMethod.PUT, "/api/v1/users/profile/*").authenticated()

                // ===== PUBLIC ENDPOINTS =====
                .requestMatchers(HttpMethod.POST, "/auth/**").permitAll()
                .requestMatchers("/api/auth/**").permitAll()
                .requestMatchers("/api/v1/users/register").permitAll()
                .requestMatchers("/api/v1/users/login").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/search/**").permitAll()
                .requestMatchers("/api/v1/users/default-song").permitAll()
                .requestMatchers("/api/v1/users/artists/active").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/users/profile").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/users/profile/photo").permitAll()
                .requestMatchers(HttpMethod.PATCH, "/api/v1/users/profile/photo").permitAll()
                .requestMatchers("/api/v1/users/me").permitAll()
                .requestMatchers("/api/v1/jurisdictions/by-location").permitAll()
                .requestMatchers("/api/v1/users/validate-referral/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/users/unsubscribe").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/users/unsubscribe").permitAll()
                // Release emails' own unsubscribe link (ReleaseAlertController): the token is the key.
                .requestMatchers(HttpMethod.GET, "/api/v1/release-alerts/unsubscribe").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/release-alerts/unsubscribe").permitAll()
                .requestMatchers("/api/v1/users/check-email").permitAll()
                .requestMatchers("/api/v1/users/check-username").permitAll()
                .requestMatchers("/api/v1/users/*/default-song").permitAll()
                .requestMatchers("/api/v1/waitlist/**").permitAll()

                // ===== PUBLIC READ-ONLY — Guest browsing =====
                // Media discovery & playback
                .requestMatchers(HttpMethod.GET, "/api/v1/media/trending/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/media/new").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/media/song/*").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/media/song/*/lyrics").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/media/song/*/likes/count").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/media/song/*/is-liked").permitAll()
                // Subgenres, moods and languages: upload form lists, browse shelves, recommended carousel
                .requestMatchers(HttpMethod.GET, "/api/v1/taxonomy").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/taxonomy/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/media/songs/browse").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/media/song/*/recommended").permitAll()
                // Measured loudness/tempo/key for levelling and Unis Mix (songs are public)
                .requestMatchers(HttpMethod.GET, "/api/v1/media/songs/analysis").permitAll()
                // Day ones: a song's First fans and Top fans (adults with public
                // profiles only; "me" is filled in when a token is sent)
                .requestMatchers(HttpMethod.GET, "/api/v1/media/song/*/fans").permitAll()
                // A playlist's saved transitions; the controller hides private playlists
                .requestMatchers(HttpMethod.GET, "/api/v1/playlists/*/mix").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/media/songs/artist/*").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/media/songs/jurisdiction/*").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/media/videos/artist/*").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/media/videos/jurisdiction/*").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/media/song/*/play").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/media/play/complete").permitAll()
                // Logged-out listening (kept apart from counted plays; see AnonymousPlayService)
                .requestMatchers(HttpMethod.POST, "/api/v1/media/song/*/anonymous-play").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/media/anonymous-play/complete").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/media/video/*/play").permitAll()
                .requestMatchers(HttpMethod.PUT, "/api/v1/songs/*/download-settings").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/songs/*/purchase").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/songs/*/purchase/confirm").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/songs/*/download").authenticated()

                // User profiles & artists (read-only)
                .requestMatchers(HttpMethod.GET, "/api/v1/users/profile/*").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/users/artist/*").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/users/artist/top").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/users/*/supporters/count").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/users/*/followers/count").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/users/*/total-plays").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/users/*/total-votes").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/users/*/total-likes").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/users/*/photos").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/users/*/awards").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/users/*/standing").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/songs/my-purchases").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/songs/my-sales").authenticated()

                // Awards & voting (read-only)
                .requestMatchers(HttpMethod.GET, "/api/v1/awards/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/vote/nominees").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/vote/leaderboards").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/vote/results").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/vote/total/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/vote/check-eligibility").permitAll()

                // Jurisdictions (all read-only)
                .requestMatchers(HttpMethod.GET, "/api/v1/jurisdictions/**").permitAll()

                // Comments (read-only)
                .requestMatchers(HttpMethod.GET, "/api/v1/comments/**").permitAll()

                // Releases: albums, EPs, mixtapes and singles (read-only)
                .requestMatchers(HttpMethod.GET, "/api/v1/releases/**").permitAll()

                // ===== CATCH-ALL: everything else under /api/v1 requires auth =====
                .requestMatchers("/api/v1/**").authenticated()
                .requestMatchers("/uploads/**").permitAll()
                .requestMatchers("/actuator/**").permitAll()
                .requestMatchers("/error/**").permitAll()
                .requestMatchers("/ws/**").permitAll()
                // AWS Security Agent domain check (404 unless UNIS_SECURITY_AGENT_TOKEN is set)
                .requestMatchers(HttpMethod.GET, "/.well-known/aws/securityagent-domain-verification.json").permitAll()
                .anyRequest().authenticated()
            )
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))
            .csrf(csrf -> csrf.disable())
            .httpBasic(basic -> basic.disable())
            .formLogin(form -> form.disable())
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            // Not signed in (no token, expired, or signed out) → 401. Spring's
            // default here is 403, which the web and mobile apps read as
            // "signed in but not allowed", so they kept a dead token. 403 now
            // only means a signed-in user lacks permission.
            .exceptionHandling(ex -> ex.authenticationEntryPoint(
                    new org.springframework.security.web.authentication.HttpStatusEntryPoint(
                            org.springframework.http.HttpStatus.UNAUTHORIZED)))
            .addFilterBefore(jwtRequestFilter, UsernamePasswordAuthenticationFilter.class)
            // After the JWT filter, so per-account limits know who is signed in.
            .addFilterAfter(new RateLimitFilter(rateLimiter), JwtRequestFilter.class)
            // After both: a team member acting for an artist (X-Unis-Act-As) on dashboard requests only.
            .addFilterAfter(new TeamActAsFilter(artistTeamService, userRepository, authUserCache), RateLimitFilter.class);

        return http.build();
    }
}