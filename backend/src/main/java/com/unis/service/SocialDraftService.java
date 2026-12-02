package com.unis.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Winner posts for the Unis social accounts, made automatically after the
 * award jobs (SocialDraftScheduler runs it a few minutes after the winner
 * emails).
 *
 * For every new award:
 *   1. Winners who turned off "Announce my wins" are skipped.
 *   2. The share card is drawn on the server (AwardCardImageService) and saved
 *      to the media bucket, because Buffer only takes images by public URL.
 *   3. Buffer gets the post on each connected Instagram and TikTok channel:
 *        Daily awards    one post per day with every winner's card (a
 *                        carousel, 10 cards at most per post)
 *        Weekly and up   one post per winner
 *      UNIS_SOCIAL_POST_MODE=draft (default) leaves them as drafts in Buffer
 *      for you to approve; =queue puts them straight into the posting queue.
 *
 * Each award is claimed before anything is sent (awards.social_handled_at),
 * so it's posted once even with two servers. If nothing reached Buffer, the
 * claim is released and the next run tries again, for up to 3 days. Admin →
 * Announcements shows the status of each award and can send one again.
 *
 * Settings (Railway variables):
 *   BUFFER_API_KEY               the key from Buffer → Settings → API (required)
 *   UNIS_SOCIAL_DRAFTS_ENABLED   false turns the job off (default true)
 *   UNIS_SOCIAL_POST_MODE        draft | queue (default draft)
 *   UNIS_SOCIAL_SERVICES         which Buffer channels get posts (default instagram,tiktok)
 */
@Service
public class SocialDraftService {

    private static final Logger log = LoggerFactory.getLogger(SocialDraftService.class);
    private static final int MAX_IMAGES = 10; // Instagram's carousel limit
    private static final int MAX_AWARDS_PER_RUN = 60;

    private final JdbcTemplate jdbc;
    private final AwardCardService cards;
    private final AwardCardImageService images;
    private final FileStorageService storage;
    private final BufferClient buffer;

    @Value("${UNIS_SOCIAL_DRAFTS_ENABLED:true}")
    private boolean enabled;

    @Value("${UNIS_SOCIAL_POST_MODE:draft}")
    private String postMode;

    @Value("${UNIS_SOCIAL_SERVICES:instagram,tiktok}")
    private String services;

    @Value("${app.frontend.url:https://unismusic.com}")
    private String frontendUrl;

    public SocialDraftService(JdbcTemplate jdbc, AwardCardService cards, AwardCardImageService images,
                              FileStorageService storage, BufferClient buffer) {
        this.jdbc = jdbc;
        this.cards = cards;
        this.images = images;
        this.storage = storage;
        this.buffer = buffer;
    }

    public boolean isActive() {
        return enabled && buffer.isConfigured();
    }

    // ═════════════════════════════════════════════════════════════════════════
    // The job
    // ═════════════════════════════════════════════════════════════════════════

    public void run() {
        if (!isActive()) return;

        // 1. Winners who said no: marked skipped, never drawn or sent.
        int skipped = jdbc.update(
                "UPDATE awards a SET social_status = 'skipped', social_error = NULL, social_handled_at = NOW() " +
                "WHERE a.social_handled_at IS NULL AND a.target_type IN ('artist', 'song') " +
                "AND a.created_at >= NOW() - INTERVAL '3 days' " +
                "AND (CASE WHEN a.target_type = 'song' " +
                "       THEN (SELECT s.artist_id FROM songs s WHERE s.song_id = a.target_id) " +
                "       ELSE a.target_id END) IN (SELECT user_id FROM users WHERE announce_wins = FALSE)");

        // 2. Claim the rest. A few minutes' wait lets the race-close run finish,
        //    so a day's winners all land in the same post.
        List<UUID> claimed = jdbc.query(
                "UPDATE awards SET social_handled_at = NOW(), social_status = 'sending', social_error = NULL " +
                "WHERE award_id IN (SELECT award_id FROM awards WHERE social_handled_at IS NULL " +
                "  AND target_type IN ('artist', 'song') " +
                "  AND created_at >= NOW() - INTERVAL '3 days' AND created_at <= NOW() - INTERVAL '3 minutes' " +
                "  ORDER BY created_at LIMIT " + MAX_AWARDS_PER_RUN + " FOR UPDATE SKIP LOCKED) " +
                "AND social_handled_at IS NULL RETURNING award_id",
                (rs, i) -> rs.getObject(1, UUID.class));
        if (claimed.isEmpty()) {
            if (skipped > 0) log.info("[SocialDrafts] action=run claimed=0 skipped={}", skipped);
            return;
        }

        List<Map<String, Object>> rows = cards.adminCards(claimed);
        // Awards whose winner's account is gone come back without a card.
        Set<UUID> found = new HashSet<>();
        rows.forEach(r -> found.add((UUID) r.get("awardId")));
        for (UUID id : claimed) {
            if (!found.contains(id)) mark(List.of(id), "skipped", "The winner's account is gone.");
        }

        List<BufferClient.Channel> channels;
        try {
            channels = targetChannels();
        } catch (Exception e) {
            release(claimed, "Couldn't reach Buffer: " + e.getMessage());
            log.warn("[SocialDrafts] action=channels status=fail err={}", e.getMessage());
            return;
        }
        if (channels.isEmpty()) {
            release(claimed, "No " + services + " channel is connected in Buffer.");
            log.warn("[SocialDrafts] action=channels status=none services={}", services);
            return;
        }

        int posts = 0, failed = 0;
        for (List<Map<String, Object>> group : groups(rows)) {
            if (sendGroup(group, channels)) posts++; else failed++;
        }
        log.info("[SocialDrafts] action=run awards={} skipped={} posts={} failed={} mode={}",
                claimed.size(), skipped, posts, failed, mode());
    }

    /** Admin → Announcements → "Send to Buffer" on one award: its own post, now. */
    public Map<String, Object> resend(UUID awardId) {
        if (!buffer.isConfigured()) {
            return Map.of("ok", false, "error", "Buffer isn't set up: add BUFFER_API_KEY in Railway.");
        }
        List<Map<String, Object>> rows = cards.adminCards(List.of(awardId));
        if (rows.isEmpty()) return Map.of("ok", false, "error", "That award is gone.");
        Map<String, Object> card = rows.get(0);
        if (!Boolean.TRUE.equals(card.get("announceWins"))) {
            return Map.of("ok", false, "error", "This winner turned off announcements.");
        }
        jdbc.update("UPDATE awards SET social_handled_at = NOW(), social_status = 'sending', social_error = NULL " +
                "WHERE award_id = ?", awardId);
        List<BufferClient.Channel> channels;
        try {
            channels = targetChannels();
        } catch (Exception e) {
            mark(List.of(awardId), "failed", "Couldn't reach Buffer: " + e.getMessage());
            return Map.of("ok", false, "error", "Couldn't reach Buffer. Try again in a minute.");
        }
        if (channels.isEmpty()) {
            mark(List.of(awardId), "failed", "No " + services + " channel is connected in Buffer.");
            return Map.of("ok", false, "error", "Connect Instagram or TikTok in Buffer first.");
        }
        boolean ok = sendGroup(List.of(card), channels);
        Map<String, Object> after = cards.adminCards(List.of(awardId)).stream().findFirst().orElse(card);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", ok);
        out.put("status", after.get("socialStatus"));
        out.put("error", after.get("socialError"));
        return out;
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Posting
    // ═════════════════════════════════════════════════════════════════════════

    /** Daily awards of the same day together (10 a post at most); everything else one by one. */
    private List<List<Map<String, Object>>> groups(List<Map<String, Object>> rows) {
        Map<String, List<Map<String, Object>>> daily = new LinkedHashMap<>();
        List<List<Map<String, Object>>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            if ("Daily".equals(r.get("interval"))) {
                daily.computeIfAbsent(String.valueOf(r.get("awardDate")), k -> new ArrayList<>()).add(r);
            } else {
                out.add(List.of(r));
            }
        }
        for (List<Map<String, Object>> day : daily.values()) {
            for (int i = 0; i < day.size(); i += MAX_IMAGES) {
                out.add(new ArrayList<>(day.subList(i, Math.min(day.size(), i + MAX_IMAGES))));
            }
        }
        return out;
    }

    /** Draws and saves every card in the group, then posts it to each channel. True if any channel took it. */
    private boolean sendGroup(List<Map<String, Object>> group, List<BufferClient.Channel> channels) {
        List<Map<String, Object>> ready = new ArrayList<>();
        List<String> urls = new ArrayList<>();
        for (Map<String, Object> card : group) {
            UUID id = (UUID) card.get("awardId");
            java.nio.file.Path tmp = null;
            try {
                byte[] png = images.renderPng(card);
                // Saved through the same path as motion covers (storeGenerated):
                // a new random name each time, so a re-sent card never shows a
                // cached old one.
                tmp = java.nio.file.Files.createTempFile("award-card-", ".png");
                java.nio.file.Files.write(tmp, png);
                String url = storage.storeGenerated(tmp, "social/awards", "png", "image/png");
                if (url == null || !url.startsWith("https://")) {
                    release(List.of(id), "This server has no public file storage (R2), so there's no image for Buffer.");
                    continue;
                }
                urls.add(url);
                ready.add(card);
            } catch (UnsupportedOperationException e) {
                release(List.of(id), "This server has no public file storage (R2), so there's no image for Buffer.");
            } catch (Exception e) {
                log.warn("[SocialDrafts] action=card status=fail awardId={} err={}", id, e.getMessage());
                release(List.of(id), "Couldn't make the card image: " + e.getMessage());
            } finally {
                try { if (tmp != null) java.nio.file.Files.deleteIfExists(tmp); } catch (Exception ignored) { }
            }
        }
        if (ready.isEmpty()) return false;

        List<UUID> ids = ready.stream().map(c -> (UUID) c.get("awardId")).toList();
        String text = ready.size() == 1 && !"Daily".equals(ready.get(0).get("interval"))
                ? String.valueOf(ready.get(0).get("caption"))
                : dailyCaption(ready);
        String title = ready.size() == 1 ? String.valueOf(ready.get(0).get("title")) : "Unis winners · " + ready.get(0).get("periodLabel");

        List<String> sentTo = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        for (BufferClient.Channel ch : channels) {
            BufferClient.Result r = buffer.createPost(ch.id(), text, urls, isDraft(), metadata(ch.service(), urls.size(), title));
            if (r.ok()) sentTo.add(ch.service());
            else errors.add(ch.service() + ": " + r.error());
        }
        if (sentTo.isEmpty()) {
            release(ids, String.join("; ", errors));
            log.warn("[SocialDrafts] action=post status=fail awards={} err={}", ids.size(), errors);
            return false;
        }
        mark(ids, "sent", errors.isEmpty() ? null : "Sent to " + String.join(", ", sentTo) + ". Failed: " + String.join("; ", errors));
        return true;
    }

    /** One post for a day's winners: who won what, then where to hear them. */
    private String dailyCaption(List<Map<String, Object>> ready) {
        StringBuilder sb = new StringBuilder();
        sb.append("The winners for ").append(ready.get(0).get("periodLabel"))
                .append(", decided by the neighborhood's votes, plays and likes.\n\n");
        for (Map<String, Object> c : ready) {
            boolean song = "song".equals(c.get("targetType"));
            String winner = song ? "“" + c.get("songTitle") + "” by " + c.get("username") : String.valueOf(c.get("username"));
            sb.append(c.get("title")).append(": ").append(winner).append("\n");
        }
        sb.append("\nCongrats for representing. Hear them on Unis: ").append(host());
        return sb.toString();
    }

    private Map<String, Object> metadata(String service, int images, String title) {
        return switch (service) {
            case "instagram" -> Map.of("instagram", Map.of(
                    "type", images > 1 ? "carousel" : "post",
                    "shouldShareToFeed", true));
            case "tiktok" -> Map.of("tiktok", Map.of("title", title.length() > 90 ? title.substring(0, 89) + "…" : title));
            default -> Map.of();
        };
    }

    private List<BufferClient.Channel> targetChannels() throws Exception {
        Set<String> wanted = new HashSet<>();
        for (String s : services.split(",")) if (!s.isBlank()) wanted.add(s.trim().toLowerCase(Locale.US));
        return buffer.channels().stream().filter(c -> wanted.contains(c.service().toLowerCase(Locale.US))).toList();
    }

    private boolean isDraft() {
        return !"queue".equalsIgnoreCase(postMode == null ? "" : postMode.trim());
    }

    private String mode() {
        return isDraft() ? "draft" : "queue";
    }

    /** Done (sent or skipped): stays claimed. */
    private void mark(List<UUID> ids, String status, String error) {
        for (UUID id : ids) {
            jdbc.update("UPDATE awards SET social_status = ?, social_error = ?, social_handled_at = NOW() WHERE award_id = ?",
                    status, trim(error), id);
        }
    }

    /** Didn't reach Buffer: unclaimed, so the next run tries again (within 3 days of the award). */
    private void release(List<UUID> ids, String error) {
        for (UUID id : ids) {
            jdbc.update("UPDATE awards SET social_status = 'failed', social_error = ?, social_handled_at = NULL WHERE award_id = ?",
                    trim(error), id);
        }
    }

    private static String trim(String s) {
        return s == null ? null : s.length() > 500 ? s.substring(0, 500) : s;
    }

    private String host() {
        try {
            String h = java.net.URI.create(frontendUrl).getHost();
            return h == null ? "unismusic.com" : h.replaceFirst("^www\\.", "");
        } catch (Exception e) {
            return "unismusic.com";
        }
    }
}
