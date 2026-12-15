package com.unis.service;

import com.unis.dto.PlaylistDtos.PlaylistSummaryResponse;
import com.unis.entity.User;
import com.unis.repository.FollowRepository;
import com.unis.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The listener profile page (Dec 2026 redesign), in one read.
 *
 *   GET  /api/v1/users/{userId}/listener-profile   everything below the hero
 *
 *   counts         followers, following
 *   isFollowing    whether the signed-in viewer follows them (null signed out)
 *   supporting     the artist they back
 *   topFour        their pinned songs. Hidden from everyone else when their
 *                  "Show my top four" switch is off; the owner still gets it,
 *                  with shown=false, so their page can say it's hidden.
 *   calledIt       songs they were a First fan on that went on to win
 *                  (DayOnesService, same rules as the song page)
 *   playlists      their public playlists with songs in them
 *   votes          their newest votes, only when "Show vote history" is on,
 *                  or to the owner. shared tells the owner who else sees them.
 *
 * Top four editing (owner only):
 *   pin(songId)           into the first free spot; refuses when all four are used
 *   unpin(songId)
 *   replace([songIds])    the whole list in order (reorder, remove)
 */
@Service
public class ListenerProfileService {

    private static final Logger log = LoggerFactory.getLogger(ListenerProfileService.class);

    public static final int TOP_FOUR = 4;
    private static final int CALLED_IT_LIMIT = 12;
    private static final int PLAYLIST_LIMIT = 20;
    private static final int VOTE_LIMIT = 20;

    private final JdbcTemplate jdbc;
    private final UserRepository userRepository;
    private final FollowRepository followRepository;
    private final PlaylistService playlistService;
    private final DayOnesService dayOnes;

    public ListenerProfileService(JdbcTemplate jdbc, UserRepository userRepository, FollowRepository followRepository,
                                  PlaylistService playlistService, DayOnesService dayOnes) {
        this.jdbc = jdbc;
        this.userRepository = userRepository;
        this.followRepository = followRepository;
        this.playlistService = playlistService;
        this.dayOnes = dayOnes;
    }

    // ── Read ────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Map<String, Object> get(UUID userId, UUID viewerId) {
        long started = System.nanoTime();
        User user = userRepository.findById(userId)
            .filter(u -> u.getDeletedAt() == null)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "This profile isn't here."));
        boolean self = userId.equals(viewerId);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("userId", userId);
        out.put("self", self);
        out.put("followers", followRepository.countByFollowed_UserId(userId));
        out.put("following", followRepository.countByFollower_UserId(userId));
        out.put("isFollowing", viewerId == null || self ? null
            : followRepository.existsByFollower_UserIdAndFollowed_UserId(viewerId, userId));
        out.put("supporting", supporting(user.getSupportedArtistId()));

        boolean topFourShown = !Boolean.FALSE.equals(user.getShowTopFour());
        if (topFourShown || self) {
            Map<String, Object> four = new LinkedHashMap<>();
            four.put("shown", topFourShown);
            four.put("songs", topFour(userId));
            out.put("topFour", four);
        } else {
            out.put("topFour", null);
        }

        out.put("calledIt", safe("called_it", userId, () -> dayOnes.calledIt(userId, CALLED_IT_LIMIT)));

        List<PlaylistSummaryResponse> playlists = safe("playlists", userId,
            () -> playlistService.publicPlaylistsOf(userId, PLAYLIST_LIMIT));
        out.put("playlists", playlists);

        boolean votesShared = Boolean.TRUE.equals(user.getShowVoteHistory());
        Map<String, Object> votes = new LinkedHashMap<>();
        votes.put("shared", votesShared);
        votes.put("items", votesShared || self ? safe("votes", userId, () -> votes(userId)) : null);
        out.put("votes", votes);

        log.debug("[ListenerProfile] action=get user={} self={} ms={}", userId, self,
            (System.nanoTime() - started) / 1_000_000);
        return out;
    }

    /** One part failing leaves that part empty instead of failing the page. */
    private <T> List<T> safe(String part, UUID userId, java.util.function.Supplier<List<T>> work) {
        try {
            return work.get();
        } catch (Exception e) {
            log.warn("[ListenerProfile] action=get part={} user={} status=fail err={}", part, userId, e.getMessage());
            return new ArrayList<>();
        }
    }

    private Map<String, Object> supporting(UUID artistId) {
        if (artistId == null) return null;
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT u.user_id, u.username, u.display_name, u.photo_url, j.name AS place " +
            "FROM users u LEFT JOIN jurisdictions j ON j.jurisdiction_id = u.jurisdiction_id " +
            "WHERE u.user_id = ? AND u.deleted_at IS NULL", artistId);
        if (rows.isEmpty()) return null;
        Map<String, Object> r = rows.get(0);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("userId", r.get("user_id"));
        m.put("username", r.get("username"));
        m.put("displayName", r.get("display_name"));
        m.put("photoUrl", r.get("photo_url"));
        m.put("place", r.get("place"));
        return m;
    }

    private List<Map<String, Object>> topFour(UUID userId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT t.position, s.song_id, s.title, s.artwork_url, s.artist_id, COALESCE(NULLIF(trim(a.display_name), ''), a.username) AS artist_name " +
            "FROM profile_top_four t " +
            "JOIN songs s ON s.song_id = t.song_id AND s.deleted_at IS NULL " +
            "LEFT JOIN users a ON a.user_id = s.artist_id " +
            "WHERE t.user_id = ? ORDER BY t.position", userId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("position", r.get("position"));
            m.put("songId", r.get("song_id"));
            m.put("title", r.get("title"));
            m.put("artworkUrl", r.get("artwork_url"));
            m.put("artistId", r.get("artist_id"));
            m.put("artistName", r.get("artist_name"));
            out.add(m);
        }
        return out;
    }

    private List<Map<String, Object>> votes(UUID userId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT v.vote_id, v.target_type, v.target_id, v.vote_date, " +
            "       j.name AS place, vi.name AS interval_name, " +
            "       COALESCE(s.title, COALESCE(NULLIF(trim(au.display_name), ''), au.username)) AS name, " +
            "       COALESCE(s.artwork_url, au.photo_url) AS image, " +
            "       COALESCE(NULLIF(trim(sa.display_name), ''), sa.username) AS artist_name " +
            "FROM votes v " +
            "LEFT JOIN songs s ON v.target_type = 'song' AND s.song_id = v.target_id AND s.deleted_at IS NULL " +
            "LEFT JOIN users sa ON sa.user_id = s.artist_id " +
            "LEFT JOIN users au ON v.target_type = 'artist' AND au.user_id = v.target_id AND au.deleted_at IS NULL " +
            "LEFT JOIN jurisdictions j ON j.jurisdiction_id = v.jurisdiction_id " +
            "LEFT JOIN voting_intervals vi ON vi.interval_id = v.interval_id " +
            "WHERE v.user_id = ? AND (s.song_id IS NOT NULL OR au.user_id IS NOT NULL) " +
            "ORDER BY v.vote_date DESC, v.created_at DESC LIMIT " + VOTE_LIMIT, userId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("voteId", r.get("vote_id"));
            m.put("targetType", r.get("target_type"));
            m.put("targetId", r.get("target_id"));
            m.put("name", r.get("name"));
            m.put("image", r.get("image"));
            m.put("artistName", r.get("artist_name"));
            m.put("place", r.get("place"));
            m.put("interval", r.get("interval_name"));
            m.put("date", String.valueOf(r.get("vote_date")));
            out.add(m);
        }
        return out;
    }

    // ── Top four editing ────────────────────────────────────────────────────

    private void requireSong(UUID songId) {
        Integer n = jdbc.queryForObject(
            "SELECT COUNT(*) FROM songs WHERE song_id = ? AND deleted_at IS NULL", Integer.class, songId);
        if (n == null || n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That song isn't on Unis anymore.");
    }

    /** Pins a song into the first free spot. Returns {"pinned", "position", "already"}. */
    @Transactional
    public Map<String, Object> pin(UUID userId, UUID songId) {
        requireSong(songId);
        List<Integer> existing = jdbc.queryForList(
            "SELECT position FROM profile_top_four WHERE user_id = ? AND song_id = ?", Integer.class, userId, songId);
        if (!existing.isEmpty()) {
            return Map.of("pinned", true, "position", existing.get(0), "already", true);
        }
        List<Integer> used = jdbc.queryForList(
            "SELECT position FROM profile_top_four WHERE user_id = ? ORDER BY position", Integer.class, userId);
        int free = 0;
        for (int p = 1; p <= TOP_FOUR; p++) {
            if (!used.contains(p)) { free = p; break; }
        }
        if (free == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Your top four is full. Remove one on your profile first.");
        }
        jdbc.update("INSERT INTO profile_top_four (user_id, position, song_id) VALUES (?, ?, ?)", userId, free, songId);
        log.info("[ListenerProfile] action=pin user={} song={} position={}", userId, songId, free);
        return Map.of("pinned", true, "position", free, "already", false);
    }

    @Transactional
    public void unpin(UUID userId, UUID songId) {
        jdbc.update("DELETE FROM profile_top_four WHERE user_id = ? AND song_id = ?", userId, songId);
        log.info("[ListenerProfile] action=unpin user={} song={}", userId, songId);
    }

    /** The whole list, left to right (reorder or remove on the profile). */
    @Transactional
    public List<Map<String, Object>> replace(UUID userId, List<UUID> songIds) {
        List<UUID> ids = new ArrayList<>(new LinkedHashSet<>(songIds == null ? List.of() : songIds));
        if (ids.size() > TOP_FOUR) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Your top four holds four songs.");
        }
        for (UUID id : ids) requireSong(id);
        jdbc.update("DELETE FROM profile_top_four WHERE user_id = ?", userId);
        int position = 1;
        for (UUID id : ids) {
            jdbc.update("INSERT INTO profile_top_four (user_id, position, song_id) VALUES (?, ?, ?)", userId, position++, id);
        }
        log.info("[ListenerProfile] action=replace user={} count={}", userId, ids.size());
        return topFour(userId);
    }
}
