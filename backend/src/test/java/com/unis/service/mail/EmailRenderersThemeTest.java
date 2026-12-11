package com.unis.service.mail;

import com.unis.service.ReleaseAlertService;
import com.unis.service.digest.WeeklyDigest;
import com.unis.service.digest.WeeklyDigestRenderer;
import com.unis.service.email.ReleaseAlertEmail;
import com.unis.service.referralnotice.ReferralNotice;
import com.unis.service.referralnotice.ReferralNoticeRenderer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The Sunday, referral and release emails draw their own sections but share the themed header. */
@DisplayName("Sunday, referral and release emails")
class EmailRenderersThemeTest {

    private static final String APP = "https://unismusic.com";

    private static WeeklyDigest digest(String theme, boolean artist) {
        WeeklyDigest.Pick top = new WeeklyDigest.Pick(UUID.randomUUID(), "artist", 1, "Kay Beats", null, null, null,
            1240, 88, 412, 97, 2, false, 160);
        WeeklyDigest.Pick second = new WeeklyDigest.Pick(UUID.randomUUID(), "artist", 2, "Lenox Lou", null, null, null,
            1080, 70, 380, 80, -1, false, 40);
        return new WeeklyDigest("Jordan", artist, "Harlem", "harlem", "Dec 1 – 7", false, true, true,
            top, null, null, List.of(top, second), new WeeklyDigest.Personal(null, 14, 3),
            APP, APP + "/unsub", "PO Box 1, New York, NY 10027", theme);
    }

    @Test
    @DisplayName("Sunday email: themed logo, 'Sunday on [logo]', and Manage emails to the right settings page")
    void sunday() {
        String html = WeeklyDigestRenderer.render(digest("purple", false)).html();
        assertThat(html).contains("/email/wordmark-purple-20.png", "/email/wordmark-purple-15.png");
        assertThat(html).contains(">Manage emails</a>", "href=\"https://unismusic.com/profile#settings\"");
        assertThat(html).doesNotContain("#settings?");

        String artist = WeeklyDigestRenderer.render(digest("purple", true)).html();
        assertThat(artist).contains("href=\"https://unismusic.com/artistDashboard#settings\"");
        assertThat(WeeklyDigestRenderer.render(digest("purple", false)).text()).contains("Manage emails: https://unismusic.com/profile#settings");
    }

    @Test
    @DisplayName("referral email: themed logo")
    void referral() {
        ReferralNotice n = new ReferralNotice(1, "Jordan", "lenoxlou", null, true, true, "JORD24", 3, 1, 0, false,
            APP, APP + "/unsub", "PO Box 1", "green");
        assertThat(ReferralNoticeRenderer.render(n).html()).contains("/email/wordmark-green-20.png");
    }

    @Test
    @DisplayName("release email: themed logo, and its button fits its card in Outlook")
    void release() {
        ReleaseAlertService.Item it = new ReleaseAlertService.Item(UUID.randomUUID(), UUID.randomUUID(), "Kay Beats", null,
            "release", UUID.randomUUID(), "single", UUID.randomUUID(), "125th & Lights", null, 1, null,
            LocalDateTime.now(), true);
        String html = ReleaseAlertEmail.render(APP, s -> s, List.of(it), APP + "/unsub", APP + "/manage", "PO Box 1", "orange").html();
        assertThat(html).contains("/email/wordmark-orange-20.png", "width:506px");
    }
}
