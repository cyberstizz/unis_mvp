package com.unis.repository;

import com.unis.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.io.IOException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;


@Repository
public interface UserRepository extends JpaRepository<User, UUID> {
    User findByUsername(String username);  // For auth

    // C5 FIX: Original findByEmail does NOT filter deleted users.
    // Keep it for cases where you need to find users regardless of deletion status
    // (e.g., checking if a deleted user's email is taken during registration).
    Optional<User> findByEmail(String email);

    // Used by UserDetailsServiceImpl for authentication.
    @Query("SELECT u FROM User u WHERE LOWER(u.email) = LOWER(:email) AND u.deletedAt IS NULL")
    Optional<User> findActiveByEmail(@Param("email") String email);

    boolean existsByReferralCode(String referralCode);

    @Query("SELECT u FROM User u LEFT JOIN FETCH u.jurisdiction WHERE u.userId = :id")
    Optional<User> findByIdWithJurisdiction(@Param("id") UUID id);

    @Query("SELECT u FROM User u LEFT JOIN FETCH u.jurisdiction LEFT JOIN FETCH u.genre WHERE u.userId = :id")
    Optional<User> findByIdWithAssociations(@Param("id") UUID id);

    @Query(value = "WITH RECURSIVE jurisdiction_hierarchy AS ( " +
            "  SELECT jurisdiction_id FROM jurisdictions WHERE jurisdiction_id = :jurisdictionId " +
            "  UNION ALL " +
            "  SELECT j.jurisdiction_id FROM jurisdictions j JOIN jurisdiction_hierarchy jh ON j.parent_jurisdiction_id = jh.jurisdiction_id " +
            ") " +
            "SELECT u.* FROM users u JOIN jurisdiction_hierarchy jh ON u.jurisdiction_id = jh.jurisdiction_id " +
            "WHERE u.role = 'artist' AND u.deleted_at IS NULL " +
            "ORDER BY ( " +
            "  COALESCE((SELECT COUNT(sp.play_id) FROM song_plays sp " +
            "            JOIN songs s ON sp.song_id = s.song_id " +
            "            WHERE s.artist_id = u.user_id), 0) " +
            "  + COALESCE((SELECT COUNT(v.vote_id) * 2 FROM votes v " +
            "              WHERE v.target_type = 'artist' AND v.target_id = u.user_id), 0) " +
            ") DESC, u.username ASC " +
            "LIMIT :limit", nativeQuery = true)
    List<User> findTopArtistsByJurisdictionWithHierarchy(@Param("jurisdictionId") UUID jurisdictionId, @Param("limit") int limit);

    @Query(value = "SELECT u.user_id, " +
               "COALESCE((SELECT COUNT(r.referral_id) * 5 FROM referrals r WHERE r.referrer_id = u.user_id), 0) + " +
               "COALESCE((SELECT COUNT(sp.play_id) * 1 FROM song_plays sp WHERE sp.user_id = u.user_id), 0) + " +
               "COALESCE((SELECT COUNT(v.vote_id) * 2 FROM votes v WHERE v.user_id = u.user_id), 0) + " +
               "FLOOR(EXTRACT(DAY FROM age(CURRENT_DATE, u.created_at)) / 30.0) * 1 + " +
               "u.score as new_score " +
               "FROM users u " +
               "GROUP BY u.user_id", nativeQuery = true)
    List<Object[]> computeUserScores();

    @Modifying
    @Query("UPDATE User u SET u.score = :score, u.level = :level WHERE u.userId = :id")
    void updateUserScoreAndLevel(@Param("id") UUID id, @Param("score") int score, @Param("level") String level);

    @Modifying
    @Query("UPDATE User u SET u.score = u.score + :increment WHERE u.userId = :id")
    void incrementScore(@Param("id") UUID id, @Param("increment") int increment);

    @Modifying
    @Query("UPDATE User u SET u.supportedArtistId = NULL WHERE u.supportedArtistId = :artistId")
    void nullifySupportedArtistForListeners(@Param("artistId") UUID artistId);

    // Live accounts only: feeds the sign-up "pick an artist" list and the
    // artists-with-preview list, which must never offer a deleted artist.
    @Query("SELECT u FROM User u WHERE u.role = :role AND u.deletedAt IS NULL ORDER BY u.score DESC")
    List<User> findByRoleOrderByScoreDesc(@Param("role") User.Role role);

    List<User> findAllByRole(User.Role role);

    boolean existsByEmail(String email);
    
    boolean existsByUsername(String username);
    
    Optional<User> findByReferralCode(String referralCode);
        
    @Query("SELECT u FROM User u WHERE u.role = :role AND u.jurisdiction.jurisdictionId = :jurisdictionId AND u.deletedAt IS NULL ORDER BY u.score DESC")
    List<User> findByRoleAndJurisdiction(@Param("role") User.Role role, @Param("jurisdictionId") UUID jurisdictionId);

    long countBySupportedArtistId(UUID artistId);

    // Fans whose supported artist is this account (account deletion re-points them).
    List<User> findBySupportedArtistId(UUID artistId);

    @Query("SELECT u FROM User u WHERE (LOWER(u.username) LIKE LOWER(CONCAT('%', :search, '%')) " +
           "OR LOWER(u.email) LIKE LOWER(CONCAT('%', :search, '%'))) AND u.deletedAt IS NULL")
    Page<User> searchUsers(@Param("search") String search, Pageable pageable);

    Page<User> findByRole(User.Role role, Pageable pageable);

    /** Top artists by score in these jurisdictions, not deleted (AwardService fallback). */
    @Query("SELECT u FROM User u WHERE u.role = :role"
         + " AND u.deletedAt IS NULL AND u.jurisdiction.jurisdictionId IN :jurisdictionIds"
         + " ORDER BY COALESCE(u.score, 0) DESC")
    List<User> findTopActiveByRoleAndJurisdictions(@Param("role") User.Role role,
                                                   @Param("jurisdictionIds") List<UUID> jurisdictionIds,
                                                   Pageable pageable);

    /**
     * Random people from one area for the circles at the top of Messages
     * (MessagingService.nearbyPeople). People with a photo come first.
     *
     * Never returned: the viewer, deleted or held accounts, staff/test
     * accounts, private profiles, anyone who only takes messages from people
     * they know (or from no one), a block in either direction, anyone the
     * viewer already has a conversation with, and anyone who isn't known to
     * be an adult (born after :bornBefore, or no birthday on file).
     */
    @Query(value = "SELECT u.* FROM users u "
         + "WHERE u.jurisdiction_id = :jurisdictionId "
         + "AND u.user_id <> :viewerId "
         + "AND u.deleted_at IS NULL "
         + "AND u.visitor_held = FALSE "
         + "AND u.exclude_from_metrics = FALSE "
         + "AND u.public_profile = TRUE "
         + "AND u.message_privacy = 'EVERYONE' "
         + "AND u.date_of_birth <= :bornBefore "
         + "AND NOT EXISTS (SELECT 1 FROM user_blocks b "
         + "  WHERE (b.blocker_id = :viewerId AND b.blocked_id = u.user_id) "
         + "     OR (b.blocker_id = u.user_id AND b.blocked_id = :viewerId)) "
         + "AND NOT EXISTS (SELECT 1 FROM conversations c "
         + "  WHERE (c.participant_one = :viewerId AND c.participant_two = u.user_id) "
         + "     OR (c.participant_one = u.user_id AND c.participant_two = :viewerId)) "
         + "ORDER BY (u.photo_url IS NOT NULL AND u.photo_url <> '') DESC, random() "
         + "LIMIT :limit", nativeQuery = true)
    List<User> findRandomNearby(@Param("viewerId") UUID viewerId,
                                @Param("jurisdictionId") UUID jurisdictionId,
                                @Param("bornBefore") java.time.LocalDate bornBefore,
                                @Param("limit") int limit);

    java.util.Optional<User> findByUnsubscribeToken(java.util.UUID token);
    
    java.util.List<User> findByEmailNotificationsTrueAndDeletedAtIsNull();

    java.util.List<User> findByPendingSupportedArtistIdIsNotNull();
}