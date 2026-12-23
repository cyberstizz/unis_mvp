package com.unis.scheduler;

import com.unis.entity.CronExecution;
import com.unis.repository.CronExecutionRepository;
import com.unis.service.EmailService;
import com.unis.service.mail.EmailBrand;
import com.unis.service.mail.EmailLayout;
import com.unis.service.mail.EmailTheme;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * LaunchEmailScheduler -- "Unis is open", the email everyone who signed up
 * before launch was promised.
 *
 * NOTHING SENDS until all three are true:
 *   1. UNIS_LAUNCH_EMAIL_ENABLED=true in Railway (off by default).
 *   2. It's launch day or later in Harlem (UNIS_LAUNCH_DATE).
 *   3. UNIS_PRELAUNCH isn't "true", so members can actually sign in.
 * Turn it on LAST on launch day, after the site itself is open on Netlify.
 * It stops by itself 7 days after launch.
 *
 * Who gets it: members who joined before launch day, confirmed their email
 * and have email updates on. Not staff or test accounts, and not visitors
 * who are still held (they get "You're in" when they're let in).
 *
 * Each member gets it once: they're claimed (users.launch_email_sent_at)
 * before the send, so two runs or two servers can't both email them.
 *
 * UNIS_LAUNCH_EMAIL_DAILY_LIMIT (default 50) is the most per UTC day. 50
 * leaves room for confirm emails under Resend's free 100 a day; on Resend
 * Pro set it to 5000 and everyone hears the same morning.
 *
 * To see it first: set UNIS_LAUNCH_EMAIL_TEST_TO to the email of a Unis
 * account. That one address gets the email (subject starts "[Test]") a few
 * minutes after the deploy, on any date, and nobody is marked as sent.
 */
@Component
public class LaunchEmailScheduler {

    private static final Logger log = LoggerFactory.getLogger(LaunchEmailScheduler.class);

    static final String JOB_NAME = "LAUNCH_EMAIL";
    private static final ZoneId HARLEM = ZoneId.of("America/New_York");
    private static final int DAYS_OPEN = 7;
    private static final int PER_RUN = 50;
    private static final long THROTTLE_MS = 600;

    private static final String COLUMNS =
            "SELECT user_id, username, email, referral_code, theme_preference, "
            + "COALESCE(visitor, FALSE) AS visitor, visitor_city, CAST(unsubscribe_token AS text) AS token FROM users ";

    private record Member(UUID id, String username, String email, String code, String theme,
                          boolean visitor, String city, String unsubscribeToken) {}

    private final JdbcTemplate jdbc;
    private final EmailService emailService;
    private final CronExecutionRepository cronExecutionRepository;
    private final boolean enabled;
    private final boolean prelaunch;
    private final LocalDate launchDate;
    private final int dailyLimit;
    private final String testTo;
    private final String appBaseUrl;
    private final String apiBaseUrl;
    private final String postalAddress;
    private boolean testDone = false;

    public LaunchEmailScheduler(
            JdbcTemplate jdbc,
            EmailService emailService,
            CronExecutionRepository cronExecutionRepository,
            @Value("${unis.launch-email.enabled:false}") boolean enabled,
            @Value("${unis.prelaunch:false}") boolean prelaunch,
            @Value("${unis.launch-date:2027-01-01}") String launchDate,
            @Value("${unis.launch-email.daily-limit:50}") int dailyLimit,
            @Value("${unis.launch-email.test-to:}") String testTo,
            @Value("${unis.app-base-url:${app.frontend.url:https://unismusic.com}}") String appBaseUrl,
            @Value("${unis.api-base-url:http://localhost:8080}") String apiBaseUrl,
            @Value("${unis.mail.postal-address:}") String postalAddress) {
        this.jdbc = jdbc;
        this.emailService = emailService;
        this.cronExecutionRepository = cronExecutionRepository;
        this.enabled = enabled;
        this.prelaunch = prelaunch;
        this.launchDate = LocalDate.parse(launchDate.trim());
        this.dailyLimit = dailyLimit;
        this.testTo = testTo == null ? "" : testTo.trim().toLowerCase();
        this.appBaseUrl = EmailBrand.trimSlash(appBaseUrl);
        this.apiBaseUrl = EmailBrand.trimSlash(apiBaseUrl);
        this.postalAddress = postalAddress;
    }

    @Scheduled(cron = "${unis.launch-email.cron:30 2/3 * * * *}", zone = "UTC")
    public void run() {
        if (!emailService.isConfigured()) return;
        if (!testTo.isEmpty() && !testDone) sendTest();

        LocalDate today = LocalDate.now(HARLEM);
        if (!enabled || prelaunch || today.isBefore(launchDate)
                || !today.isBefore(launchDate.plusDays(DAYS_OPEN))) return;

        // Resend refused last time: wait an hour between tries.
        Optional<CronExecution> last = cronExecutionRepository.findTopByJobNameOrderByStartedAtDesc(JOB_NAME);
        if (last.isPresent() && "FAILED".equals(last.get().getStatus())
                && last.get().getStartedAt().isAfter(LocalDateTime.now().minusMinutes(60))) return;

        List<Member> waiting;
        try {
            Integer sentToday = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM users WHERE launch_email_sent_at >= date_trunc('day', NOW() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC'",
                    Integer.class);
            int room = Math.min(PER_RUN, dailyLimit - (sentToday == null ? 0 : sentToday));
            if (room <= 0) return;
            waiting = waiting(room);
        } catch (Exception e) {
            log.error("[LaunchEmail] action=run status=error phase=query err={}", e.getMessage());
            return;
        }
        if (waiting.isEmpty()) return;

        CronExecution exec = cronExecutionRepository.save(new CronExecution(JOB_NAME));
        int sent = 0;
        int failed = 0;
        List<UUID> failedInARow = new ArrayList<>();
        for (Member m : waiting) {
            // Claimed first. 0 rows = another run or server has them.
            if (jdbc.update("UPDATE users SET launch_email_sent_at = NOW() "
                    + "WHERE user_id = ? AND launch_email_sent_at IS NULL", m.id()) == 0) continue;
            if (send(m, false)) {
                sent++;
                failedInARow.clear();
            } else {
                failed++;
                failedInARow.add(m.id());
                // Three in a row is Resend itself (quota, key), not bad addresses.
                if (failedInARow.size() == 3) break;
            }
            sleep();
        }
        // Resend refusing everything: put those people back in the queue. A lone
        // bad address in the middle of a good run stays marked and isn't retried.
        boolean refused = failedInARow.size() >= 3 || (sent == 0 && failed > 0);
        if (refused) {
            for (UUID id : failedInARow) {
                jdbc.update("UPDATE users SET launch_email_sent_at = NULL WHERE user_id = ?", id);
            }
        }

        log.info("[LaunchEmail] action=run status={} sent={} failed={}", refused ? "refused" : "ok", sent, failed);
        if (refused) {
            exec.markFailed(sent + " sent, then Resend refused. Check the Railway logs for [Email].");
        } else {
            exec.markSuccess(sent);
            if (failed > 0) exec.setErrorMessage(failed + " failed");
        }
        cronExecutionRepository.save(exec);
    }

    private List<Member> waiting(int limit) {
        // created_at is written in the server's own time zone.
        LocalDateTime launchStart = launchDate.atStartOfDay(HARLEM)
                .withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
        return jdbc.query(COLUMNS + """
                WHERE launch_email_sent_at IS NULL
                  AND created_at < ?
                  AND email_verified = TRUE
                  AND email_notifications = TRUE
                  AND deleted_at IS NULL
                  AND exclude_from_metrics = FALSE
                  AND COALESCE(visitor_held, FALSE) = FALSE
                  AND email IS NOT NULL AND email <> ''
                ORDER BY created_at
                LIMIT ?
                """, (rs, i) -> member(rs), Timestamp.valueOf(launchStart), limit);
    }

    private static Member member(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Member(rs.getObject("user_id", UUID.class), rs.getString("username"), rs.getString("email"),
                rs.getString("referral_code"), rs.getString("theme_preference"),
                rs.getBoolean("visitor"), rs.getString("visitor_city"), rs.getString("token"));
    }

    private void sendTest() {
        testDone = true; // once per deploy, whatever happens
        try {
            List<Member> found = jdbc.query(COLUMNS + "WHERE lower(email) = ? AND deleted_at IS NULL LIMIT 1",
                    (rs, i) -> member(rs), testTo);
            if (found.isEmpty()) {
                log.warn("[LaunchEmail] action=test status=skip reason=no_account_with_that_email");
                return;
            }
            log.info("[LaunchEmail] action=test sent={}", send(found.get(0), true));
        } catch (Exception e) {
            log.error("[LaunchEmail] action=test status=error err={}", e.getMessage());
        }
    }

    private boolean send(Member m, boolean test) {
        try {
            String unsubscribe = apiBaseUrl + "/api/v1/users/unsubscribe?token=" + m.unsubscribeToken();
            EmailLayout.Rendered mail = render(m, unsubscribe);
            return emailService.send(m.email(), (test ? "[Test] " : "") + mail.subject(), mail.html(), mail.text(),
                    Map.of("List-Unsubscribe", "<" + unsubscribe + ">",
                           "List-Unsubscribe-Post", "List-Unsubscribe=One-Click"), "launch");
        } catch (Exception e) {
            log.error("[LaunchEmail] action=send status=error member={} err={}", m.id(), e.getMessage());
            return false;
        }
    }

    private EmailLayout.Rendered render(Member m, String unsubscribe) {
        String name = m.username() == null || m.username().isBlank() ? "there" : m.username().trim();
        String city = m.city() == null || m.city().isBlank() ? "your city" : m.city();
        EmailLayout layout = EmailLayout.start(appBaseUrl, EmailTheme.of(m.theme()),
                        "Unis is open",
                        m.visitor() ? "Harlem’s music is live. Come listen and vote." : "Harlem’s first races are on. Come vote.",
                        "Now open")
                .intro("The doors are open", "You’re in, " + name + ".",
                        m.visitor()
                            ? "Unis is live in Harlem. Sign in, listen, and vote for anyone you love in the Unis-wide race. Races for " + city + " start when it opens."
                            : "You joined before we opened, and today Unis is live. Sign in, hear who’s in the race, and cast your first vote.")
                .button("Open Unis", appBaseUrl + "/login");
        if (m.code() != null && !m.code().isBlank()) {
            layout.codeBox("Your invite code", m.code(),
                    "Unis is invite-only. Friends join with it at "
                    + appBaseUrl.replaceFirst("^https?://", "") + "/join/" + m.code());
        }
        return layout.footer("You got this because you signed up for Unis before it opened.",
                List.<String[]>of(new String[]{"Open Unis", appBaseUrl + "/"}, new String[]{"Unsubscribe", unsubscribe}),
                postalAddress);
    }

    private static void sleep() {
        try {
            Thread.sleep(THROTTLE_MS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }
}
