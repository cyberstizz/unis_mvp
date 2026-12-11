package com.unis.service.mail;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The unsubscribe pages, in the email look and the reader's theme. */
@DisplayName("EmailSettingsPage")
class EmailSettingsPageTest {

    private static final String APP = "https://unismusic.com/";

    @Test
    @DisplayName("the confirm page shows the themed logo and a button that posts back")
    void confirmPage() {
        String html = EmailSettingsPage.html(APP, EmailTheme.of("red"), "Unsubscribe from Unis emails?", "You'll stop…",
            "Unsubscribe", "Keep my emails", APP, false);

        assertThat(html).contains("src=\"https://unismusic.com/email/wordmark-red-20.png\"", "alt=\"Unis\"");
        assertThat(html).contains("background:#B51C24");
        assertThat(html).contains("<form method=\"post\">",
            "<input type=\"hidden\" name=\"List-Unsubscribe\" value=\"One-Click\">",
            "<button type=\"submit\">Unsubscribe</button>");
        assertThat(html).contains(">Keep my emails</a>");
        assertThat(html).doesNotContain("<script", "&#10003;");
    }

    @Test
    @DisplayName("the done page has a check mark and no form")
    void donePage() {
        String html = EmailSettingsPage.html(APP, EmailTheme.UNIS_BLUE, "You're unsubscribed", "Done.",
            null, "Open Unis", APP, true);
        assertThat(html).contains("&#10003;", "You&#39;re unsubscribed", "wordmark-blue-20.png");
        assertThat(html).doesNotContain("<form");
    }

    @Test
    @DisplayName("text is escaped")
    void escapes() {
        String html = EmailSettingsPage.html(APP, null, "<b>Hi</b>", "a & b", null, null, null, false);
        assertThat(html).contains("&lt;b&gt;Hi&lt;/b&gt;", "a &amp; b");
    }

    @Test
    @DisplayName("the page may load images from the web app and nothing else")
    void contentSecurityPolicy() {
        String csp = EmailSettingsPage.contentSecurityPolicy(APP);
        assertThat(csp).contains("default-src 'none'", "img-src https://unismusic.com;", "form-action 'self'", "frame-ancestors 'none'");
        assertThat(csp).doesNotContain("script-src");
    }

    @Test
    @DisplayName("the image origin keeps a port, and falls back to the live site")
    void origin() {
        assertThat(EmailSettingsPage.contentSecurityPolicy("http://localhost:5173/")).contains("img-src http://localhost:5173;");
        assertThat(EmailSettingsPage.contentSecurityPolicy(null)).contains("img-src https://unismusic.com;");
        assertThat(EmailSettingsPage.contentSecurityPolicy("not a url")).contains("img-src https://unismusic.com;");
    }
}
