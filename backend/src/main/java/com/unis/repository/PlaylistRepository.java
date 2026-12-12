package com.unis.repository;

import com.unis.entity.Playlist;
import com.unis.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PlaylistRepository extends JpaRepository<Playlist, UUID> {

    // --- Legacy (kept for backward compat) ---
    List<Playlist> findByUser(User user);

    // --- Personal playlists for authenticated user ---
    @Query("SELECT p FROM Playlist p WHERE p.user.userId = :userId AND p.deletedAt IS NULL ORDER BY p.updatedAt DESC")
    List<Playlist> findByOwner(@Param("userId") UUID userId);

    // --- Single playlist ignoring soft delete filter (for admin recovery) ---
    @Query("SELECT p FROM Playlist p WHERE p.playlistId = :id")
    Optional<Playlist> findByIdIncludingDeleted(@Param("id") UUID id);

    // --- Discovery: public playlists by jurisdiction ---
    @Query("SELECT p FROM Playlist p WHERE p.visibility = 'public' AND p.deletedAt IS NULL " +
           "AND p.jurisdiction.jurisdictionId = :jId ORDER BY p.followerCount DESC")
    List<Playlist> findPublicByJurisdiction(@Param("jId") UUID jurisdictionId);

    // --- Discovery: public playlists FROM a place (Discover page, Dec 2026) ---
    // A public playlist belongs to a place when it was set to that place
    // (community playlists), or, when it has no place of its own, when the
    // person who made it lives there. Rolls the place's sub-areas up (Harlem
    // = Uptown + Downtown). Empty playlists and deleted makers are left out.
    @Query(value =
        "WITH RECURSIVE tree AS ( " +
        "  SELECT jurisdiction_id FROM jurisdictions WHERE jurisdiction_id = :jId " +
        "  UNION ALL " +
        "  SELECT j.jurisdiction_id FROM jurisdictions j " +
        "  JOIN tree t ON j.parent_jurisdiction_id = t.jurisdiction_id " +
        ") " +
        "SELECT p.* FROM playlist p " +
        "LEFT JOIN users u ON u.user_id = p.created_by " +
        "WHERE p.visibility = 'public' AND p.deleted_at IS NULL AND p.song_count > 0 " +
        "AND (u.user_id IS NULL OR u.deleted_at IS NULL) " +
        "AND ( p.jurisdiction_id IN (SELECT jurisdiction_id FROM tree) " +
        "   OR (p.jurisdiction_id IS NULL AND u.jurisdiction_id IN (SELECT jurisdiction_id FROM tree)) ) " +
        "ORDER BY p.follower_count DESC, p.song_count DESC, p.updated_at DESC " +
        "LIMIT :lim OFFSET :off",
        nativeQuery = true)
    List<Playlist> findPublicFromPlace(@Param("jId") UUID jurisdictionId,
                                       @Param("lim") int limit,
                                       @Param("off") int offset);

    // Listener profile "Playlists": one person's public playlists that have
    // songs in them, most followed first.
    @Query(value = "SELECT p.* FROM playlist p " +
            "WHERE p.created_by = :uid AND p.visibility = 'public' AND p.deleted_at IS NULL AND p.song_count > 0 " +
            "ORDER BY p.follower_count DESC, p.updated_at DESC LIMIT :lim", nativeQuery = true)
    List<Playlist> findPublicByCreator(@Param("uid") UUID userId, @Param("lim") int limit);

    // --- Discovery: all public playlists (global browse) ---
    @Query("SELECT p FROM Playlist p WHERE p.visibility = 'public' AND p.deletedAt IS NULL " +
           "ORDER BY p.followerCount DESC")
    List<Playlist> findAllPublic();

    // --- Community playlists for a jurisdiction ---
    @Query("SELECT p FROM Playlist p WHERE p.type = 'community' AND p.visibility = 'public' " +
           "AND p.deletedAt IS NULL AND p.jurisdiction.jurisdictionId = :jId " +
           "ORDER BY p.followerCount DESC")
    List<Playlist> findCommunityByJurisdiction(@Param("jId") UUID jurisdictionId);

    // --- Official playlists ---
    @Query("SELECT p FROM Playlist p WHERE p.type = 'official' AND p.deletedAt IS NULL " +
           "ORDER BY p.updatedAt DESC")
    List<Playlist> findOfficialPlaylists();

    // --- Search public playlists by name ---
    @Query("SELECT p FROM Playlist p WHERE p.visibility = 'public' AND p.deletedAt IS NULL " +
           "AND LOWER(p.name) LIKE LOWER(CONCAT('%', :q, '%')) ORDER BY p.followerCount DESC")
    List<Playlist> searchPublicPlaylists(@Param("q") String query);

    // --- Soft delete ---
    // Returns how many rows changed: 1 if this call deleted the playlist, 0 if it
    // was already deleted. Callers use that so a double-click or a retried
    // request can't run delete side effects (like taking points back) twice.
    @Modifying
    @Query("UPDATE Playlist p SET p.deletedAt = :now WHERE p.playlistId = :id AND p.deletedAt IS NULL")
    int softDelete(@Param("id") UUID playlistId, @Param("now") LocalDateTime now);

    // Flips the 10-follower flag only if it hasn't flipped yet. Returns 1 for the
    // single call that wins, 0 for everyone else, so the bonus is paid exactly
    // once even if two follows land at the same moment.
    @Modifying
    @Query("UPDATE Playlist p SET p.followerMilestoneAwarded = true " +
           "WHERE p.playlistId = :id AND p.followerMilestoneAwarded = false")
    int markFollowerMilestoneAwarded(@Param("id") UUID playlistId);

    // --- Denormalized counter updates (atomic, no race conditions) ---
    @Modifying
    @Query("UPDATE Playlist p SET p.followerCount = p.followerCount + :delta WHERE p.playlistId = :id")
    void updateFollowerCount(@Param("id") UUID playlistId, @Param("delta") int delta);

    @Modifying
    @Query("UPDATE Playlist p SET p.songCount = p.songCount + :delta WHERE p.playlistId = :id")
    void updateSongCount(@Param("id") UUID playlistId, @Param("delta") int delta);
}