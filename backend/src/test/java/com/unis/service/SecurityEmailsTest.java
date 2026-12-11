package com.unis.service;

import com.unis.service.mail.EmailLayout;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/** Confirm email, password reset and password changed: the reader's theme, the logo, and what they say. */
@DisplayName("Security emails")
class SecurityEmailsTest {

    private static final String APP = "https://unismusic.com";

    @Test
    @DisplayName("confirm email: the reader's theme, 'Welcome to [logo]', the invite code, no unsubscribe")
    void verification() {
        EmailLayout.Rendered mail = EmailService.verificationEmail(APP, "kay@example.com", "kaybeats",
            APP + "/verify-email?token=t", "KAYB24", "orange");
        String html = mail.html();

        assertThat(mail.subject()).isEqualTo("Confirm your email for Unis");
        assertThat(html).contains("/email/wordmark-orange-20.png", "/email/wordmark-orange-15.png");
        assertThat(html).contains("fillcolor=\"#C44B0A\"");
        assertThat(html).contains("KAYB24", "unismusic.com/join/KAYB24", "kay@example.com");
        assertThat(html).doesNotContain("Unsubscribe");
    }

    @Test
    @DisplayName("password reset: the reader's theme and the link")
    void reset() {
        String html = EmailService.resetEmail(APP, "kaybeats", APP + "/reset-password?token=r", "green").html();
        assertThat(html).contains("/email/wordmark-green-20.png", "fillcolor=\"#0F7A3E\"", "/reset-password?token=r", "@kaybeats");
        assertThat(html).doesNotContain("Unsubscribe");
    }

    @Test
    @DisplayName("password changed: when (New York time), signed out elsewhere, and a way back if it wasn't them")
    void passwordChanged() {
        // 19:37 UTC on Dec 11 is 2:37 PM in New York (EST).
        ZonedDateTime at = ZonedDateTime.of(2026, 12, 11, 19, 37, 0, 0, ZoneOffset.UTC);
        EmailLayout.Rendered mail = EmailService.passwordChangedEmail(APP + "/", "kaybeats", "purple", at);
        String html = mail.html();

        assertThat(mail.subject()).isEqualTo("Your Unis password was changed");
        assertThat(html).contains("Dec 11, 2026 at 2:37 PM ET", "@kaybeats", "signed out on your other devices");
        assertThat(html).contains("Wasn’t you?", "Reset my password", "href=\"https://unismusic.com/login\"");
        assertThat(html).contains("/email/wordmark-purple-20.png", "border:1px solid #8d6fd1");
        assertThat(html).doesNotContain("Unsubscribe");
        assertThat(mail.text()).contains("Reset my password: https://unismusic.com/login");
    }

    @Test
    @DisplayName("no theme on the account is Unis blue")
    void noThemeIsBlue() {
        ZonedDateTime at = ZonedDateTime.of(2026, 7, 1, 16, 5, 0, 0, ZoneOffset.UTC);
        String html = EmailService.passwordChangedEmail(APP, null, null, at).html();
        assertThat(html).contains("wordmark-blue-20.png", "Jul 1, 2026 at 12:05 PM ET", "your Unis account");
    }
}
