package com.unis.scheduler;

import com.unis.service.SocialDraftService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Winner posts to Buffer: at ten past every hour (nine minutes after
 * RaceCloseScheduler closes the races that just ended, five after the winner
 * emails), SocialDraftService turns new awards into Instagram and TikTok
 * posts in Buffer. Does nothing until BUFFER_API_KEY is set;
 * UNIS_SOCIAL_DRAFTS_ENABLED=false turns it off.
 */
@Component
public class SocialDraftScheduler {

    private static final Logger log = LoggerFactory.getLogger(SocialDraftScheduler.class);

    private final SocialDraftService drafts;

    public SocialDraftScheduler(SocialDraftService drafts) {
        this.drafts = drafts;
    }

    @Scheduled(cron = "0 10 * * * *", zone = "UTC")
    public void postWinners() {
        if (!drafts.isActive()) return;
        try {
            drafts.run();
        } catch (Exception e) {
            log.error("[SocialDrafts] action=run status=error err={}", e.getMessage());
        }
    }
}
