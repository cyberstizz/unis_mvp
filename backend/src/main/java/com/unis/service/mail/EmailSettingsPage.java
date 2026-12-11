package com.unis.service.mail;

import java.net.URI;

import static com.unis.service.mail.EmailBrand.*;

/**
 * The small web page an unsubscribe link opens ("Unsubscribe from Unis
 * emails?", "You're unsubscribed"), in the same look as the emails: the dark
 * page, the Unis logo and the button, in the reader's theme.
 *
 * <p>Served straight from the API with no scripts: the only thing it loads is
 * the logo, from the web app (see {@link #contentSecurityPolicy}). The
 * confirm button is a form that posts back to the same address, so a mail
 * scanner opening the link never unsubscribes anyone.
 *
 * <p>Pure Java, no Spring. Callers pass plain text; everything is escaped here.
 */
public final class EmailSettingsPage {

    private static final String SYSTEM_FONT =
        "-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif";

    private EmailSettingsPage() {}

    /**
     * The page.
     *
     * @param formButton  the confirm button's label ("Unsubscribe"); null for a page with no form
     * @param linkLabel   a quieter link under it ("Keep my emails", "Open Unis"); may be null
     * @param linkUrl     where that link goes
     * @param done        true on the "it's done" page: a check mark above the heading
     */
    public static String html(String appBaseUrl, EmailTheme theme, String title, String text,
                              String formButton, String linkLabel, String linkUrl, boolean done) {
        EmailTheme t = theme == null ? EmailTheme.UNIS_BLUE : theme;
        StringBuilder h = new StringBuilder(4_000);
        h.append("<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">")
         .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
         .append("<meta name=\"robots\" content=\"noindex\">")
         .append("<meta name=\"color-scheme\" content=\"dark\">")
         .append("<title>Unis email settings</title>")
         .append("<style>")
         .append("html,body{margin:0;min-height:100%;background:").append(BG).append(";color:").append(INK)
         .append(";font-family:").append(SYSTEM_FONT).append(";}")
         .append(".bar{height:3px;background:").append(t.fill()).append(";}")
         .append("main{max-width:440px;margin:0 auto;padding:64px 24px 40px;text-align:center;}")
         .append(".logo{display:block;width:").append(LOGO_WIDTH).append("px;height:").append(LOGO_HEIGHT)
         .append("px;margin:0 auto 32px;border:0;color:").append(INK).append(";font-weight:800;font-size:18px;}")
         .append(".done{width:56px;height:56px;line-height:56px;margin:0 auto 18px;border-radius:999px;background:").append(CARD)
         .append(";border:1px solid ").append(LINE).append(";color:").append(UP).append(";font-size:24px;font-weight:800;}")
         .append("h1{font-size:24px;line-height:30px;letter-spacing:-0.02em;font-weight:800;margin:0 0 12px;}")
         .append("p{color:").append(INK_2).append(";font-size:15px;line-height:23px;margin:0 0 26px;}")
         .append("form{margin:0 0 12px;}")
         .append("button{width:100%;height:52px;border-radius:14px;border:1px solid ").append(t.ring()).append(";background:").append(t.fill())
         .append(";color:").append(t.onFill()).append(";font:inherit;font-size:16px;font-weight:700;cursor:pointer;}")
         .append("button:focus-visible,a:focus-visible{outline:2px solid ").append(t.ink()).append(";outline-offset:3px;}")
         .append(".second{display:block;box-sizing:border-box;width:100%;height:48px;line-height:46px;border-radius:14px;border:1px solid #3a4157;")
         .append("color:").append(INK).append(";font-size:15px;font-weight:700;text-decoration:none;}")
         .append("footer{text-align:center;color:").append(INK_3).append(";font-size:12px;line-height:18px;padding:0 24px 28px;}")
         .append("</style></head><body>")
         .append("<div class=\"bar\"></div><main>")
         .append("<img class=\"logo\" src=\"").append(attr(logoUrl(appBaseUrl, t))).append("\" width=\"").append(LOGO_WIDTH)
         .append("\" height=\"").append(LOGO_HEIGHT).append("\" alt=\"Unis\">");
        if (done) h.append("<div class=\"done\" aria-hidden=\"true\">&#10003;</div>");
        h.append("<h1>").append(esc(title)).append("</h1>")
         .append("<p>").append(esc(text)).append("</p>");
        if (formButton != null && !formButton.isBlank()) {
            // Posts back to this same address (token included); Gmail, Yahoo and
            // Apple Mail send the same body for their own one-click button.
            h.append("<form method=\"post\">")
             .append("<input type=\"hidden\" name=\"List-Unsubscribe\" value=\"One-Click\">")
             .append("<button type=\"submit\">").append(esc(formButton)).append("</button></form>");
        }
        if (linkLabel != null && !linkLabel.isBlank() && linkUrl != null) {
            h.append("<a class=\"second\" href=\"").append(attr(linkUrl)).append("\">").append(esc(linkLabel)).append("</a>");
        }
        h.append("</main><footer>Unis Music Corporation</footer></body></html>");
        return h.toString();
    }

    /**
     * The page's Content-Security-Policy: no scripts at all, styles only from
     * the page itself, images only from the web app (the logo), the form may
     * only post back here, and no other site may frame it.
     */
    public static String contentSecurityPolicy(String appBaseUrl) {
        return "default-src 'none'; style-src 'unsafe-inline'; img-src " + origin(appBaseUrl)
            + "; form-action 'self'; frame-ancestors 'none'; base-uri 'none'";
    }

    /** scheme://host[:port] of the web app; the live site if the setting is missing or odd. */
    static String origin(String appBaseUrl) {
        try {
            URI u = URI.create(trimSlash(appBaseUrl));
            if (u.getScheme() == null || u.getHost() == null) return "https://unismusic.com";
            return u.getScheme() + "://" + u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
        } catch (IllegalArgumentException e) {
            return "https://unismusic.com";
        }
    }
}
