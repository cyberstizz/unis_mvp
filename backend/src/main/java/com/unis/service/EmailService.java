package com.unis.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import com.unis.service.mail.EmailBrand;
import com.unis.service.mail.EmailLayout;
import com.unis.service.mail.EmailTheme;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class EmailService {

    private static final Logger log = LoggerFactory.getLogger(EmailService.class);

    @Value("${resend.api.key:}")
    private String resendApiKey;

    @Value("${resend.from.email:noreply@charleslambjr.com}")
    private String fromEmail;

    /** Display name for emails sent with send(): inboxes show "Unis" instead of the bare address. */
    @Value("${resend.from.name:Unis}")
    private String fromName;

    /** The live site, for the logo and links in the confirm and reset emails. */
    @Value("${unis.app-base-url:${app.frontend.url:https://unismusic.com}}")
    private String appBaseUrl;

    private final HttpClient httpClient = HttpClient.newHttpClient();
    private static final ObjectMapper mapper = new ObjectMapper();

    /** Unis is a New York company: times in emails are New York times. */
    private static final ZoneId EASTERN = ZoneId.of("America/New_York");
    private static final DateTimeFormatter CHANGED_AT = DateTimeFormatter.ofPattern("MMM d, yyyy 'at' h:mm a", Locale.US);

    /**
     * The mailing address every email footer shows (UNIS_MAIL_POSTAL_ADDRESS in
     * Railway). Handed to EmailBrand once at startup, so emails built anywhere
     * get it without passing it around.
     */
    @Value("${unis.mail.postal-address:}")
    public void setPostalAddress(String postalAddress) {
        EmailBrand.setDefaultPostalAddress(postalAddress);
    }

    /** "Unis <hello@unismusic.com>": inboxes show the name, not the bare address. */
    private String from() {
        return (fromName == null || fromName.isBlank()) ? fromEmail : fromName + " <" + fromEmail + ">";
    }

    /** True when a Resend API key is configured. Lets callers (e.g. the digest
     *  scheduler) skip cleanly in local dev rather than firing doomed requests. */
    public boolean isConfigured() {
        return resendApiKey != null && !resendApiKey.isBlank();
    }

    /**
     * Generic transactional send via Resend. Provider-agnostic from the
     * caller's view: the digest scheduler hands over a rendered email and
     * doesn't care that Resend is underneath. Moving to Amazon SES later
     * changes only the body of this method.
     *
     * Never throws -- failure is logged and returned as false so a batch
     * caller can keep going through the rest of its recipients.
     */
    public boolean sendTransactional(String toEmail, String subject, String htmlContent) {
        if (!isConfigured()) {
            log.info("[Email] action=send status=skip reason=not_configured to={}", toEmail);
            return false;
        }
        if (toEmail == null || toEmail.isBlank()) {
            log.info("[Email] action=send status=skip reason=no_recipient");
            return false;
        }

        String normalizedEmail = toEmail.toLowerCase();
        long startNs = System.nanoTime();
        try {
            Map<String, String> payload = Map.of(
                    "from", from(),
                    "to", normalizedEmail,
                    "subject", subject,
                    "html", htmlContent
            );
            String jsonPayload = mapper.writeValueAsString(payload);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.resend.com/emails"))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + resendApiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            long ms = (System.nanoTime() - startNs) / 1_000_000;
            int code = response.statusCode();

            if (code >= 200 && code < 300) {
                log.info("[Email] action=send status=ok to={} httpStatus={} durationMs={}", normalizedEmail, code, ms);
                return true;
            }
            log.error("[Email] action=send status=fail to={} httpStatus={} durationMs={} body={}", normalizedEmail, code, ms, response.body());
            return false;
        } catch (Exception e) {
            long ms = (System.nanoTime() - startNs) / 1_000_000;
            log.error("[Email] action=send status=error to={} durationMs={} err={}", normalizedEmail, ms, e.getMessage());
            return false;
        }
    }

    /**
     * A full send for emails people subscribe to (the Sunday email): sender
     * name ("Unis &lt;noreply@…&gt;"), a plain-text part next to the HTML, extra
     * headers (List-Unsubscribe), and a Resend tag for filtering in the
     * Resend dashboard. Retries once, after a second, when Resend says to
     * slow down (HTTP 429).
     *
     * Never throws -- failure is logged and returned as false.
     */
    public boolean send(String toEmail, String subject, String html, String text,
                        Map<String, String> headers, String tag) {
        if (!isConfigured()) {
            log.info("[Email] action=send status=skip reason=not_configured to={}", toEmail);
            return false;
        }
        if (toEmail == null || toEmail.isBlank()) {
            log.info("[Email] action=send status=skip reason=no_recipient");
            return false;
        }

        String normalizedEmail = toEmail.trim().toLowerCase();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("from", from());
        payload.put("to", List.of(normalizedEmail));
        payload.put("subject", subject);
        payload.put("html", html);
        if (text != null && !text.isBlank()) payload.put("text", text);
        if (headers != null && !headers.isEmpty()) payload.put("headers", headers);
        if (tag != null && !tag.isBlank()) payload.put("tags", List.of(Map.of("name", "category", "value", tag)));

        long startNs = System.nanoTime();
        try {
            String jsonPayload = mapper.writeValueAsString(payload);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.resend.com/emails"))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + resendApiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 429) {
                Thread.sleep(1000);
                response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            }
            long ms = (System.nanoTime() - startNs) / 1_000_000;
            int code = response.statusCode();
            if (code >= 200 && code < 300) {
                log.info("[Email] action=send status=ok tag={} to={} httpStatus={} durationMs={}", tag, normalizedEmail, code, ms);
                return true;
            }
            log.error("[Email] action=send status=fail tag={} to={} httpStatus={} durationMs={} body={}", tag, normalizedEmail, code, ms, response.body());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("[Email] action=send status=interrupted to={}", normalizedEmail);
            return false;
        } catch (Exception e) {
            long ms = (System.nanoTime() - startNs) / 1_000_000;
            log.error("[Email] action=send status=error tag={} to={} durationMs={} err={}", tag, normalizedEmail, ms, e.getMessage());
            return false;
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Security emails: confirm email, password reset, password changed
    // ═════════════════════════════════════════════════════════════════════════
    // Drawn in the reader's own theme (users.theme_preference; at sign-up, the
    // one they just picked), logo included. No unsubscribe link: they send even
    // when email updates are off. The rendering is static so tests can read it.

    /**
     * The password reset email. The link opens the account, so it's never
     * written to the logs in production. Without a Resend key (local dev) it
     * shows at DEBUG.
     */
    public void sendResetEmail(String toEmail, String username, String resetUrl, String theme) {
        String normalizedEmail = toEmail.toLowerCase();
        if (!isConfigured()) {
            log.info("=== PASSWORD RESET EMAIL (no Resend key configured) ===");
            log.info("To: {}", normalizedEmail);
            log.debug("URL: {}", resetUrl);
            log.info("========================================================");
            return;
        }
        EmailLayout.Rendered mail = resetEmail(appBaseUrl, username, resetUrl, theme);
        if (!send(normalizedEmail, mail.subject(), mail.html(), mail.text(), null, "password_reset")) {
            log.warn("[Email] action=password_reset status=not_sent (the link is never logged)");
        }
    }

    /**
     * The confirm-your-email email, sent at sign-up. It carries the new
     * member's own invite code (null leaves the box out): before launch nobody
     * can sign in, so this is where they keep it. The link is never written to
     * the logs in production. Without a Resend key (local dev) it shows at DEBUG.
     */
    public void sendVerificationEmail(String toEmail, String username, String verifyUrl, String referralCode, String theme) {
        String normalizedEmail = toEmail.toLowerCase();
        if (!isConfigured()) {
            log.info("=== EMAIL VERIFICATION (no Resend key configured) ===");
            log.info("To: {}", normalizedEmail);
            log.debug("URL: {}", verifyUrl);
            log.info("=====================================================");
            return;
        }
        EmailLayout.Rendered mail = verificationEmail(appBaseUrl, normalizedEmail, username, verifyUrl, referralCode, theme);
        if (!send(normalizedEmail, mail.subject(), mail.html(), mail.text(), null, "verify_email")) {
            log.warn("[Email] action=verify_email status=not_sent (the link is never logged)");
        }
    }

    /**
     * "Your password was changed": sent after every password change, from
     * Settings or from a reset link. If it wasn't them, it points them to a
     * reset. Never throws, so a failed send never undoes the change.
     */
    public void sendPasswordChangedEmail(String toEmail, String username, String theme) {
        if (toEmail == null || toEmail.isBlank()) return;
        String normalizedEmail = toEmail.trim().toLowerCase();
        if (!isConfigured()) {
            log.info("[Email] action=password_changed status=skip reason=not_configured to={}", normalizedEmail);
            return;
        }
        try {
            EmailLayout.Rendered mail = passwordChangedEmail(appBaseUrl, username, theme, ZonedDateTime.now(EASTERN));
            send(normalizedEmail, mail.subject(), mail.html(), mail.text(), null, "password_changed");
        } catch (RuntimeException e) {
            log.error("[Email] action=password_changed status=error to={} err={}", normalizedEmail, e.getMessage());
        }
    }

    /** The password reset email, rendered. */
    public static EmailLayout.Rendered resetEmail(String appBaseUrl, String username, String resetUrl, String theme) {
        String name = displayName(username);
        String handle = username == null || username.isBlank() ? "your account" : "@" + username.trim();
        return EmailLayout.start(appBaseUrl, EmailTheme.of(theme),
                        "Reset your Unis password",
                        "This link works for 1 hour. Didn’t ask? Ignore this email and nothing changes.",
                        "Password reset")
                .intro("Password reset", "Choose a new password, " + name + ".",
                        "Someone asked to reset the password for " + handle + ". If that was you, pick a new one below.")
                .button("Choose a new password", resetUrl)
                .note("The link works for 1 hour, one time.")
                .callout("✓", EmailBrand.UP, "Didn’t ask for this?",
                        "Ignore this email. Your password stays the same, and nobody can change it without this link.")
                .linkFallback(resetUrl)
                .paragraph("Unis will never ask for your password by email, text or DM.")
                .footer("You got this because someone asked to reset the password on your Unis account. "
                        + "Security emails like this one send even when email updates are off.",
                        List.<String[]>of(new String[]{"Open Unis", EmailBrand.trimSlash(appBaseUrl) + "/"}), null);
    }

    /** The confirm-your-email email, rendered. */
    public static EmailLayout.Rendered verificationEmail(String appBaseUrl, String email, String username, String verifyUrl,
                                                         String referralCode, String theme) {
        EmailLayout layout = EmailLayout.start(appBaseUrl, EmailTheme.of(theme),
                        "Confirm your email for Unis",
                        "One tap and you’re in. The link works for 24 hours.",
                        "Confirm email")
                .intro("Welcome to Unis", "Confirm it’s you, " + displayName(username) + ".",
                        "One tap confirms " + email + " and turns your Unis account on.")
                .button("Confirm my email", verifyUrl)
                .note("The link works for 24 hours.");
        if (referralCode != null && !referralCode.isBlank()) {
            layout.codeBox("Your invite code", referralCode,
                    "Unis is invite-only. Friends join with it at "
                    + EmailBrand.trimSlash(appBaseUrl).replaceFirst("^https?://", "") + "/join/" + referralCode);
        }
        return layout
                .steps("Once you’re in", List.of(
                        "Find the artists in your area.",
                        "Like, follow and share the songs you love.",
                        "Share your code. You earn a share when friends listen."))
                .linkFallback(verifyUrl)
                .paragraph("Didn’t make a Unis account? Ignore this email and nothing happens.")
                .footer("You got this because this address was used to make a Unis account. "
                        + "Security emails like this one send even when email updates are off.",
                        List.<String[]>of(new String[]{"Open Unis", EmailBrand.trimSlash(appBaseUrl) + "/"}), null);
    }

    /** "Your password was changed", rendered, for a change at {@code at} (shown in New York time). */
    public static EmailLayout.Rendered passwordChangedEmail(String appBaseUrl, String username, String theme, ZonedDateTime at) {
        String app = EmailBrand.trimSlash(appBaseUrl);
        String name = displayName(username);
        String handle = username == null || username.isBlank() ? "your Unis account" : "@" + username.trim();
        String when = CHANGED_AT.format(at.withZoneSameInstant(EASTERN)) + " ET";
        return EmailLayout.start(appBaseUrl, EmailTheme.of(theme),
                        "Your Unis password was changed",
                        "Was this you? Then you’re all set. If not, reset your password now.",
                        "Security")
                .intro("Password changed", "Your password was changed, " + name + ".",
                        "The password for " + handle + " changed on " + when + ". You’ve been signed out on your other devices.")
                .callout("✓", EmailBrand.UP, "Was this you?", "You’re all set. There’s nothing else to do.")
                .callout("!", "#ff8a8a", "Wasn’t you?", "Someone may have your old password. Reset it now to lock them out.")
                .button("Reset my password", app + "/login")
                .note("On the sign-in page, tap Forgot password.")
                .paragraph("Unis will never ask for your password by email, text or DM.")
                .footer("You got this because the password on your Unis account changed. "
                        + "Security emails like this one send even when email updates are off.",
                        List.<String[]>of(new String[]{"Open Unis", app + "/"}), null);
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Your invite code ("Email me my code" on the Coming Soon page)
    // ═════════════════════════════════════════════════════════════════════════

    /**
     * The member's own invite code, sent when they ask for it. Never throws.
     * Without a Resend key (local dev) the code is logged instead.
     */
    public void sendInviteCodeEmail(String toEmail, String username, String code, String theme) {
        if (toEmail == null || toEmail.isBlank() || code == null || code.isBlank()) return;
        String normalizedEmail = toEmail.trim().toLowerCase();
        if (!isConfigured()) {
            log.info("[Email] action=invite_code status=skip reason=not_configured to={} code={}", normalizedEmail, code);
            return;
        }
        try {
            EmailLayout.Rendered mail = inviteCodeEmail(appBaseUrl, username, code, theme);
            send(normalizedEmail, mail.subject(), mail.html(), mail.text(), null, "invite_code");
        } catch (RuntimeException e) {
            log.error("[Email] action=invite_code status=error to={} err={}", normalizedEmail, e.getMessage());
        }
    }

    /** The invite code email, rendered. */
    public static EmailLayout.Rendered inviteCodeEmail(String appBaseUrl, String username, String code, String theme) {
        String app = EmailBrand.trimSlash(appBaseUrl);
        String shown = app.replaceFirst("^https?://", "") + "/join/" + code;
        return EmailLayout.start(appBaseUrl, EmailTheme.of(theme),
                        "Your Unis invite code",
                        "Here it is: " + code + ". Friends join with it at " + shown + ".",
                        "Invite code")
                .intro("Your invite code", "Here’s your code, " + displayName(username) + ".",
                        "Unis is invite-only, so this code is how your friends get in. Share it, or forward this email.")
                .codeBox("Your invite code", code, "Friends join at " + shown)
                .steps("How friends join", List.of(
                        "They go to " + shown + ". Your code fills itself in.",
                        "They finish signing up.",
                        "When the friends you bring in listen, you earn a share."))
                .paragraph("Didn’t ask for this? You can ignore it. Nothing on your account changed.")
                .footer("You got this because someone asked for the invite code on this Unis account.",
                        List.<String[]>of(new String[]{"Open Unis", app + "/"}), null);
    }

    private static String displayName(String name) {
        return name == null || name.isBlank() ? "there" : name.trim();
    }
}
