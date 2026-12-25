package com.unis.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * A voter's own record, for the Votes tab on their page: how many votes they
 * have cast, how many of those picks won, and the newest picks with the race
 * and area each was in.
 *
 * A pick won when the same song or artist took the award for the same race
 * length and area, closing at the end of the period the vote was cast in
 * (RaceClockService.periodContaining). "Your stats" counts wins the same way
 * (ListeningStatsService.votes); keep the two in step.
 */
@Service
public class VoteRecordService {

    /** Newest picks sent with their name and picture. */
    static final int PICKS = 100;
    private static final int BATCH = 1000;

    private final JdbcTemplate jdbc;

    public VoteRecordService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, Object> record(UUID userId) {
        List<Map<String, Object>> votes = jdbc.queryForList(
            "SELECT v.vote_id, v.target_id, v.interval_id, v.jurisdiction_id, v.vote_date, vi.name AS interval_name " +
            "FROM votes v LEFT JOIN voting_intervals vi ON vi.interval_id = v.interval_id " +
            "WHERE v.user_id = ? ORDER BY v.vote_date DESC, v.created_at DESC", userId);

        Set<UUID> targets = new HashSet<>();
        for (Map<String, Object> v : votes) targets.add((UUID) v.get("target_id"));
        Set<String> awards = awardKeys(new ArrayList<>(targets));

        Set<UUID> winners = new HashSet<>();
        for (Map<String, Object> v : votes) {
            if (v.get("interval_name") == null || v.get("vote_date") == null) continue;
            LocalDate voted = ((Date) v.get("vote_date")).toLocalDate();
            LocalDate closes = RaceClockService.periodContaining((String) v.get("interval_name"), voted)[1];
            if (awards.contains(key(v.get("target_id"), v.get("interval_id"), v.get("jurisdiction_id"), Date.valueOf(closes)))) {
                winners.add((UUID) v.get("vote_id"));
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cast", votes.size());
        out.put("won", winners.size());
        out.put("picks", picks(userId, winners));
        return out;
    }

    private Set<String> awardKeys(List<UUID> ids) {
        Set<String> keys = new HashSet<>();
        for (int i = 0; i < ids.size(); i += BATCH) {
            List<UUID> part = ids.subList(i, Math.min(i + BATCH, ids.size()));
            String marks = String.join(",", Collections.nCopies(part.size(), "?"));
            for (Map<String, Object> a : jdbc.queryForList(
                    "SELECT target_id, interval_id, jurisdiction_id, award_date FROM awards WHERE target_id IN (" + marks + ")",
                    part.toArray())) {
                keys.add(key(a.get("target_id"), a.get("interval_id"), a.get("jurisdiction_id"), a.get("award_date")));
            }
        }
        return keys;
    }

    private static String key(Object target, Object interval, Object area, Object date) {
        return target + "|" + interval + "|" + area + "|" + date;
    }

    /** Picks whose song or artist is still on Unis. */
    private List<Map<String, Object>> picks(UUID userId, Set<UUID> winners) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT v.vote_id, v.target_type, v.target_id, v.vote_date, " +
                "       j.name AS place, vi.name AS interval_name, " +
                "       COALESCE(s.title, NULLIF(trim(au.display_name), ''), au.username) AS name, " +
                "       COALESCE(s.artwork_url, au.photo_url) AS image " +
                "FROM votes v " +
                "LEFT JOIN songs s ON v.target_type = 'song' AND s.song_id = v.target_id AND s.deleted_at IS NULL " +
                "LEFT JOIN users au ON v.target_type = 'artist' AND au.user_id = v.target_id AND au.deleted_at IS NULL " +
                "LEFT JOIN jurisdictions j ON j.jurisdiction_id = v.jurisdiction_id " +
                "LEFT JOIN voting_intervals vi ON vi.interval_id = v.interval_id " +
                "WHERE v.user_id = ? AND (s.song_id IS NOT NULL OR au.user_id IS NOT NULL) " +
                "ORDER BY v.vote_date DESC, v.created_at DESC LIMIT " + PICKS, userId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("voteId", r.get("vote_id"));
            m.put("targetType", r.get("target_type"));
            m.put("targetId", r.get("target_id"));
            m.put("name", r.get("name"));
            m.put("image", r.get("image"));
            m.put("place", r.get("place"));
            m.put("interval", r.get("interval_name"));
            m.put("date", String.valueOf(r.get("vote_date")));
            m.put("won", winners.contains((UUID) r.get("vote_id")));
            out.add(m);
        }
        return out;
    }
}
