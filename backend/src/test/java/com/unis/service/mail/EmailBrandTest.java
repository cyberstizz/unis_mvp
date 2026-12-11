package com.unis.service.mail;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The shared email pieces: the themed logo, the kicker logo, buttons, the footer and the dark-mode guards. */
@DisplayName("EmailBrand")
class EmailBrandTest {

    private static final String APP = "https://unismusic.com/";

    @AfterEach
    void clearAddress() {
        EmailBrand.setDefaultPostalAddress("");
    }

    @Test
    @DisplayName("the header shows the new logo in the reader's theme, over a bar in that colour")
    void headerLogoIsThemed() {
        StringBuilder h = new StringBuilder();
        EmailBrand.header(h, APP, APP, "Security", EmailTheme.of("purple"));
        String html = h.toString();

        assertThat(html).contains("src=\"https://unismusic.com/email/wordmark-purple-20.png\"");
        assertThat(html).contains("width=\"91\"", "height=\"20\"", "alt=\"Unis\"");
        assertThat(html).contains("bgcolor=\"#4A1A8C\"");
        assertThat(html).contains(">Security<");
    }

    @Test
    @DisplayName("a missing theme falls back to the blue logo")
    void headerFallsBackToBlue() {
        StringBuilder h = new StringBuilder();
        EmailBrand.header(h, APP, APP, null, null);
        assertThat(h.toString()).contains("/email/wordmark-blue-20.png");
    }

    @Test
    @DisplayName("a kicker that names Unis shows the logo instead of the word")
    void kickerSwapsUnisForLogo() {
        String html = EmailBrand.kicker("Welcome to Unis", EmailTheme.of("green"), APP);

        assertThat(html).contains("src=\"https://unismusic.com/email/wordmark-green-15.png\"");
        assertThat(html).contains("width=\"69\"", "height=\"15\"", "alt=\"Unis\"");
        assertThat(html).contains("Welcome to ");
        // With the image taken out, the word itself is gone (only the alt text says it).
        assertThat(html.replaceAll("<img[^>]*>", "")).doesNotContain("Unis");
    }

    @Test
    @DisplayName("the logo can sit in the middle of a kicker")
    void kickerLogoMidSentence() {
        String html = EmailBrand.kicker("Sunday on Unis tonight", EmailTheme.UNIS_BLUE, APP);
        assertThat(html).contains("Sunday on ", "wordmark-blue-15.png", " tonight");
    }

    @Test
    @DisplayName("a kicker without Unis is plain text, and the theme colours it")
    void kickerWithoutUnis() {
        String html = EmailBrand.kicker("Out now", EmailTheme.of("red"), APP);
        assertThat(html).contains("Out now", "color:#ff9096");
        assertThat(html).doesNotContain("<img");
    }

    @Test
    @DisplayName("with no app address the kicker keeps the word")
    void kickerWithoutAppKeepsWord() {
        assertThat(EmailBrand.kicker("Welcome to Unis", EmailTheme.UNIS_BLUE, null))
            .contains("Welcome to Unis")
            .doesNotContain("<img");
    }

    @Test
    @DisplayName("buttons have a drawn twin for Outlook on Windows, the width of the column")
    void buttonHasOutlookShape() {
        String html = EmailBrand.button("https://unismusic.com/login", "Open Unis", EmailTheme.UNIS_BLUE, true);
        assertThat(html).contains("<!--[if mso]>", "v:roundrect", "width:552px", "height:52px",
            "fillcolor=\"#1E50EB\"", "<!--[if !mso]><!-- -->");
    }

    @Test
    @DisplayName("purple and dianna buttons get a lighter ring so they don't sink into the page")
    void lowContrastThemesGetARing() {
        assertThat(EmailBrand.button("u", "Go", EmailTheme.of("purple"), true)).contains("border:1px solid #8d6fd1");
        assertThat(EmailBrand.button("u", "Go", EmailTheme.of("dianna"), true)).contains("border:1px solid #a8873a");
        assertThat(EmailBrand.button("u", "Go", EmailTheme.UNIS_BLUE, true)).contains("border:1px solid #1E50EB");
    }

    @Test
    @DisplayName("yellow buttons keep dark text")
    void yellowButtonDarkText() {
        assertThat(EmailBrand.button("u", "Go", EmailTheme.of("yellow"), true)).contains("color:#111111");
    }

    @Test
    @DisplayName("a narrower button tells Outlook its own width")
    void buttonOutlookWidth() {
        assertThat(EmailBrand.button("u", "Play it first", EmailTheme.UNIS_BLUE, true, 506)).contains("width:506px");
    }

    @Test
    @DisplayName("the footer shows the configured mailing address, and a given one wins")
    void footerAddress() {
        EmailBrand.setDefaultPostalAddress("PO Box 1, New York, NY 10027");
        List<String[]> links = List.<String[]>of(new String[]{"Open Unis", APP});

        StringBuilder h = new StringBuilder();
        EmailBrand.footer(h, "Why", links, null);
        assertThat(h.toString()).contains("Unis Music Corporation &middot; PO Box 1, New York, NY 10027");
        assertThat(EmailBrand.footerText("Why", links, null)).contains("Unis Music Corporation, PO Box 1, New York, NY 10027");

        StringBuilder given = new StringBuilder();
        EmailBrand.footer(given, "Why", links, "PO Box 9");
        assertThat(given.toString()).contains("PO Box 9").doesNotContain("PO Box 1,");
    }

    @Test
    @DisplayName("no footer text is smaller than 12px")
    void footerMinimumSize() {
        StringBuilder h = new StringBuilder();
        EmailBrand.footer(h, "Why", List.<String[]>of(new String[]{"Unsubscribe", "u"}), "PO Box 1");
        assertThat(h.toString()).doesNotContain("font-size:11px");
    }

    @Test
    @DisplayName("closing the page adds Gmail's text guard, background gradients and Outlook's colour rules")
    void closeAddsDarkModeGuards() {
        StringBuilder h = new StringBuilder();
        EmailBrand.open(h, "Subject", "Preview", "");
        h.append("<tr><td style=\"background-color:#10131b;\"><p style=\"margin:0;color:#f4f5f8;\">Hello</p></td></tr>");
        EmailBrand.close(h);
        String html = h.toString();

        assertThat(html).contains("<span class=\"gs\"><span class=\"gd\">Hello</span></span>");
        assertThat(html).contains("background-image:linear-gradient(#10131b,#10131b)");
        assertThat(html).contains("background-image:linear-gradient(#07080c,#07080c)");
        assertThat(html).contains("[data-ogsc] .oc-f4f5f8", "[data-ogsb] .ob-10131b");
        assertThat(html).contains("u + .body .gs{background:#000;mix-blend-mode:screen;}");
        assertThat(html).contains("<body class=\"body");
        assertThat(html).doesNotContain("/*unis-outlook-rules*/");
    }

    @Test
    @DisplayName("text with an image in it is never put through the blend (it would turn the image negative)")
    void closeLeavesImagesAlone() {
        StringBuilder h = new StringBuilder();
        EmailBrand.open(h, "S", "", "");
        h.append("<tr><td>").append(EmailBrand.kicker("Welcome to Unis", EmailTheme.UNIS_BLUE, APP)).append("</td></tr>");
        EmailBrand.close(h);
        String html = h.toString();

        int img = html.indexOf("wordmark-blue-15.png");
        assertThat(img > 0).isTrue();
        // From the start of the line to the image: the text's own guard is
        // already closed, and nothing else wraps the image.
        String lineToImg = html.substring(html.lastIndexOf("<p", img), img);
        assertThat(lineToImg).contains("<span class=\"gs\"><span class=\"gd\">Welcome to </span></span><img");
        assertThat(lineToImg.indexOf("class=\"gs\"")).isEqualTo(lineToImg.lastIndexOf("class=\"gs\""));
    }

    @Test
    @DisplayName("a cell that already has a picture behind it keeps it")
    void closeKeepsBackgroundImages() {
        StringBuilder h = new StringBuilder();
        EmailBrand.open(h, "S", "", "");
        h.append("<tr><td style=\"background-color:#171b26;background-image:url('https://x/y.jpg');\">&nbsp;</td></tr>");
        EmailBrand.close(h);
        assertThat(h.toString()).doesNotContain("linear-gradient(#171b26,#171b26)");
        assertThat(h.toString()).contains("url('https://x/y.jpg')");
    }
}
