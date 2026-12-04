package com.unis.service.mail;

import java.util.Locale;

/**
 * The colour an email is drawn in: the reader's Unis theme (users.theme_preference),
 * or Unis blue.
 *
 * <p>Security emails (confirm email, password reset) always use {@link #UNIS_BLUE}:
 * people should recognise those at a glance, whoever they are. Everything else uses
 * the reader's own theme. Emails to people who aren't Unis users (sponsors) use blue.
 *
 * @param fill    buttons, rings, lit tiles
 * @param ink     the same colour, light enough to read as text on the dark ground
 * @param onFill  text on a {@code fill} button (dark on yellow, white on the rest)
 * @param tint    a deep shade for pills, no-photo tiles and tinted cards
 * @param tintInk an initial or label drawn on {@code tint}
 * @param glow    the top of the referral hero card's glow
 */
public record EmailTheme(String name, String fill, String ink, String onFill,
                         String tint, String tintInk, String glow) {

    public static final EmailTheme UNIS_BLUE =
            new EmailTheme("blue", "#1E50EB", "#8fa8ff", "#ffffff", "#14204d", "#7f95e8", "#14225a");

    private static final EmailTheme ORANGE =
            new EmailTheme("orange", "#C44B0A", "#ffab7a", "#ffffff", "#3a1a08", "#e08a55", "#3d1c0a");
    private static final EmailTheme RED =
            new EmailTheme("red", "#B51C24", "#ff9096", "#ffffff", "#3a0d10", "#e06a70", "#3f1014");
    private static final EmailTheme GREEN =
            new EmailTheme("green", "#0F7A3E", "#6fe0a0", "#ffffff", "#0a2a18", "#4fbf80", "#0d3220");
    private static final EmailTheme PURPLE =
            new EmailTheme("purple", "#4A1A8C", "#c3a2ff", "#ffffff", "#1f0f3a", "#a283e0", "#24124a");
    private static final EmailTheme YELLOW =
            new EmailTheme("yellow", "#C49A0A", "#f5cf4a", "#111111", "#3a2e08", "#d9b545", "#3a2e0a");
    private static final EmailTheme DIANNA =
            new EmailTheme("dianna", "#5d4703", "#d9b45a", "#ffffff", "#2a2005", "#c09a45", "#2e2408");

    /** The theme for a users.theme_preference value; Unis blue for null or anything unknown. */
    public static EmailTheme of(String preference) {
        if (preference == null) return UNIS_BLUE;
        return switch (preference.trim().toLowerCase(Locale.US)) {
            case "orange" -> ORANGE;
            case "red" -> RED;
            case "green" -> GREEN;
            case "purple" -> PURPLE;
            case "yellow" -> YELLOW;
            case "dianna" -> DIANNA;
            default -> UNIS_BLUE;
        };
    }
}
