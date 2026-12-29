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

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * DateChangeEmailScheduler -- one email to everyone who signed up, saying the
 * January 1 opening has moved and Unis opens at 1,000 members.
 *
 * NOTHING SENDS until UNIS_DATE_EMAIL_ENABLED=true in Railway (off by default).
 * Run sql/V2026_12p__date_change_email.sql in Supabase before deploying.
 *
 * Who gets it: members who confirmed their email and have email updates on.
 * Not staff or test accounts. Each member gets it once: they're claimed
 * (users.date_email_sent_at) before the send.
 *
 * UNIS_DATE_EMAIL_DAILY_LIMIT (default 80) is the most per UTC day, which
 * leaves room for confirm emails under Resend's free 100 a day.
 *
 * To see it first: set UNIS_DATE_EMAIL_TEST_TO to the email of a Unis account.
 * That one address gets it (subject starts "[Test]") a few minutes after the
 * deploy, and nobody is marked as sent.
 *
 * Once everyone has it, set UNIS_DATE_EMAIL_ENABLED back to false, or people
 * who join later will get it too.
 */
@Component
public class DateChangeEmailScheduler {

    private static final Logger log = LoggerFactory.getLogger(DateChangeEmailScheduler.class);

    static final String JOB_NAME = "DATE_CHANGE_EMAIL";
    private static final int PER_RUN = 50;
    private static final long THROTTLE_MS = 600;

    private static final String COLUMNS =
            "SELECT user_id, username, email, referral_code, theme_preference, "
            + "CAST(unsubscribe_token AS text) AS token FROM users ";

    private record Member(UUID id, String username, String email, String code, String theme,
                          String unsubscribeToken) {}

    private final JdbcTemplate jdbc;
    private final EmailService emailService;
    private final CronExecutionRepository cronExecutionRepository;
    private final boolean enabled;
    private final int dailyLimit;
    private final String testTo;
    private final String appBaseUrl;
    private final String apiBaseUrl;
    private final String postalAddress;
    private boolean testDone = false;

    public DateChangeEmailScheduler(
            JdbcTemplate jdbc,
            EmailService emailService,
            CronExecutionRepository cronExecutionRepository,
            @Value("${unis.date-email.enabled:false}") boolean enabled,
            @Value("${unis.date-email.daily-limit:80}") int dailyLimit,
            @Value("${unis.date-email.test-to:}") String testTo,
            @Value("${unis.app-base-url:${app.frontend.url:https://unismusic.com}}") String appBaseUrl,
            @Value("${unis.api-base-url:http://localhost:8080}") String apiBaseUrl,
            @Value("${unis.mail.postal-address:}") String postalAddress) {
        this.jdbc = jdbc;
        this.emailService = emailService;
        this.cronExecutionRepository = cronExecutionRepository;
        this.enabled = enabled;
        this.dailyLimit = dailyLimit;
        this.testTo = testTo == null ? "" : testTo.trim().toLowerCase();
        this.appBaseUrl = EmailBrand.trimSlash(appBaseUrl);
        this.apiBaseUrl = EmailBrand.trimSlash(apiBaseUrl);
        this.postalAddress = postalAddress;
    }

    @Scheduled(cron = "${unis.date-email.cron:45 1/3 * * * *}", zone = "UTC")
    public void run() {
        if (!emailService.isConfigured()) return;
        if (!testTo.isEmpty() && !testDone) sendTest();

        if (!enabled) return;

        // Resend refused last time: wait an hour between tries.
        Optional<CronExecution> last = cronExecutionRepository.findTopByJobNameOrderByStartedAtDesc(JOB_NAME);
        if (last.isPresent() && "FAILED".equals(last.get().getStatus())
                && last.get().getStartedAt().isAfter(LocalDateTime.now().minusMinutes(60))) return;

        List<Member> waiting;
        try {
            Integer sentToday = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM users WHERE date_email_sent_at >= date_trunc('day', NOW() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC'",
                    Integer.class);
            int room = Math.min(PER_RUN, dailyLimit - (sentToday == null ? 0 : sentToday));
            if (room <= 0) return;
            waiting = waiting(room);
        } catch (Exception e) {
            log.error("[DateEmail] action=run status=error phase=query err={}", e.getMessage());
            return;
        }
        if (waiting.isEmpty()) return;

        CronExecution exec = cronExecutionRepository.save(new CronExecution(JOB_NAME));
        int sent = 0;
        int failed = 0;
        List<UUID> failedInARow = new ArrayList<>();
        for (Member m : waiting) {
            // Claimed first. 0 rows = another run or server has them.
            if (jdbc.update("UPDATE users SET date_email_sent_at = NOW() "
                    + "WHERE user_id = ? AND date_email_sent_at IS NULL", m.id()) == 0) continue;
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
                jdbc.update("UPDATE users SET date_email_sent_at = NULL WHERE user_id = ?", id);
            }
        }

        log.info("[DateEmail] action=run status={} sent={} failed={}", refused ? "refused" : "ok", sent, failed);
        if (refused) {
            exec.markFailed(sent + " sent, then Resend refused. Check the Railway logs for [Email].");
        } else {
            exec.markSuccess(sent);
            if (failed > 0) exec.setErrorMessage(failed + " failed");
        }
        cronExecutionRepository.save(exec);
    }

    private List<Member> waiting(int limit) {
        return jdbc.query(COLUMNS + """
                WHERE date_email_sent_at IS NULL
                  AND email_verified = TRUE
                  AND email_notifications = TRUE
                  AND deleted_at IS NULL
                  AND exclude_from_metrics = FALSE
                  AND email IS NOT NULL AND email <> ''
                ORDER BY created_at
                LIMIT ?
                """, (rs, i) -> member(rs), limit);
    }

    private static Member member(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Member(rs.getObject("user_id", UUID.class), rs.getString("username"), rs.getString("email"),
                rs.getString("referral_code"), rs.getString("theme_preference"),
                rs.getString("token"));
    }

    private void sendTest() {
        testDone = true; // once per deploy, whatever happens
        try {
            List<Member> found = jdbc.query(COLUMNS + "WHERE lower(email) = ? AND deleted_at IS NULL LIMIT 1",
                    (rs, i) -> member(rs), testTo);
            if (found.isEmpty()) {
                log.warn("[DateEmail] action=test status=skip reason=no_account_with_that_email");
                return;
            }
            log.info("[DateEmail] action=test sent={}", send(found.get(0), true));
        } catch (Exception e) {
            log.error("[DateEmail] action=test status=error err={}", e.getMessage());
        }
    }

    private boolean send(Member m, boolean test) {
        try {
            String unsubscribe = apiBaseUrl + "/api/v1/users/unsubscribe?token=" + m.unsubscribeToken();
            EmailLayout.Rendered mail = render(m, unsubscribe);
            return emailService.send(m.email(), (test ? "[Test] " : "") + mail.subject(), mail.html(), mail.text(),
                    Map.of("List-Unsubscribe", "<" + unsubscribe + ">",
                           "List-Unsubscribe-Post", "List-Unsubscribe=One-Click"), "date_change");
        } catch (Exception e) {
            log.error("[DateEmail] action=send status=error member={} err={}", m.id(), e.getMessage());
            return false;
        }
    }

    private EmailLayout.Rendered render(Member m, String unsubscribe) {
        String name = m.username() == null || m.username().isBlank() ? "there" : m.username().trim();
        boolean code = m.code() != null && !m.code().isBlank();
        EmailLayout layout = EmailLayout.start(appBaseUrl, EmailTheme.of(m.theme()),
                        "Unis opens at 1,000 members",
                        "January 1 is moving. Your account is safe, and here’s what happens next.",
                        "New opening plan")
                .intro("A change of plan", "We’re moving the opening, " + name + ".",
                        "Unis won’t open on January 1 as we told you. The early response has been great, "
                        + "and we’re taking the time to get Unis fully ready.")
                .paragraph("We open at 1,000 members. Unis runs on votes, and we want yours to count in a real race from the first day.")
                .paragraph("Your account and your invite code are safe, and there’s nothing you need to do. "
                        + "We’ll email you as soon as there’s an opening date.");
        if (code) {
            layout.codeBox("Your invite code", m.code(),
                    "Want it sooner? Everyone who joins with your code gets us closer: "
                    + appBaseUrl.replaceFirst("^https?://", "") + "/join/" + m.code());
        }
        layout.paragraph("Thank you for being here this early. The Unis team");
        return layout.footer("You got this because you signed up for Unis before it opened.",
                List.<String[]>of(new String[]{"Visit Unis", appBaseUrl + "/"}, new String[]{"Unsubscribe", unsubscribe}),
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
