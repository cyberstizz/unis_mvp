package com.unis.service.mail;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Whole emails built with EmailLayout wear the reader's theme from top to bottom. */
@DisplayName("EmailLayout")
class EmailLayoutTest {

    private static final String APP = "https://unismusic.com";

    private static EmailLayout.Rendered email(String theme) {
        return EmailLayout.start(APP, EmailTheme.of(theme), "Subject", "Preview", "Label")
            .intro("Welcome to Unis", "Heading", "Lead")
            .button("Open Unis", APP + "/login")
            .footer("Why", List.<String[]>of(new String[]{"Open Unis", APP + "/"}), null);
    }

    @Test
    @DisplayName("every theme gets its own logo, in the header and in the kicker, and its own button")
    void everyThemeIsItsOwn() {
        String[][] themes = {
            {"blue", "#1E50EB"}, {"orange", "#C44B0A"}, {"red", "#B51C24"}, {"green", "#0F7A3E"},
            {"purple", "#4A1A8C"}, {"yellow", "#C49A0A"}, {"dianna", "#5d4703"}
        };
        for (String[] t : themes) {
            String html = email(t[0]).html();
            assertThat(html).contains("/email/wordmark-" + t[0] + "-20.png");
            assertThat(html).contains("/email/wordmark-" + t[0] + "-15.png");
            assertThat(html).contains("fillcolor=\"" + t[1] + "\"");
        }
    }

    @Test
    @DisplayName("an unknown theme is Unis blue")
    void unknownThemeIsBlue() {
        assertThat(email("plaid").html()).contains("wordmark-blue-20.png");
        assertThat(email(null).html()).contains("wordmark-blue-20.png");
    }

    @Test
    @DisplayName("two buttons side by side each tell Outlook half the width")
    void halfButtons() {
        String html = EmailLayout.start(APP, EmailTheme.UNIS_BLUE, "S", "P", "L")
            .buttons("Yes", APP + "/y", "No", APP + "/n")
            .footer("Why", List.of(), null).html();
        assertThat(html).contains("width:271px");
    }

    @Test
    @DisplayName("the plain-text part keeps the word Unis")
    void plainTextKeepsWord() {
        assertThat(email("green").text()).contains("Heading", "Open Unis: https://unismusic.com/login", "Unis Music Corporation");
    }
}
