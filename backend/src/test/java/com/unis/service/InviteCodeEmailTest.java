package com.unis.service;

import com.unis.service.mail.EmailLayout;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** "Email me my code": the member's own invite code, in their theme. */
@DisplayName("Invite code email")
class InviteCodeEmailTest {

    private static final String APP = "https://unismusic.com/";

    @Test
    @DisplayName("shows the code, the join link and how friends join, in the reader's theme")
    void codeAndLink() {
        EmailLayout.Rendered mail = EmailService.inviteCodeEmail(APP, "kaybeats", "KAYB24", "green");
        String html = mail.html();

        assertThat(mail.subject()).isEqualTo("Your Unis invite code");
        assertThat(html).contains("KAYB24", "unismusic.com/join/KAYB24", "Here’s your code, kaybeats.");
        assertThat(html).contains("/email/wordmark-green-20.png", "How friends join");
        assertThat(html).doesNotContain("Unsubscribe");
        assertThat(mail.text()).contains("KAYB24", "unismusic.com/join/KAYB24");
    }

    @Test
    @DisplayName("no name or theme still reads well, in Unis blue")
    void noNameNoTheme() {
        String html = EmailService.inviteCodeEmail(APP, null, "JORD24", null).html();
        assertThat(html).contains("Here’s your code, there.", "wordmark-blue-20.png", "JORD24");
    }
}
