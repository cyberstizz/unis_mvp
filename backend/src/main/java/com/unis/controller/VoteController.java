package com.unis.controller;

import com.unis.dto.LeaderboardDto;
import com.unis.dto.VoteHistoryDto;
import com.unis.dto.VoteRequest;
import com.unis.entity.Vote;
import com.unis.entity.VotingInterval;
import com.unis.entity.Song;
import com.unis.entity.Genre;
import com.unis.entity.Jurisdiction;
import com.unis.entity.User;
import com.unis.util.SecurityUtils;
import com.unis.repository.UserRepository;
import com.unis.repository.SongRepository;
import com.unis.repository.VoteRepository;
import com.unis.repository.GenreRepository;
import com.unis.repository.JurisdictionRepository;
import com.unis.repository.VotingIntervalRepository;
import com.unis.service.AwardService;
import com.unis.service.RaceClockService;
import com.unis.service.VoteRecordService;
import com.unis.service.VoteService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/vote")
public class VoteController {
    @Autowired
    private VoteService voteService;

    @Autowired
    private AwardService awardService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private GenreRepository genreRepository;

    @Autowired
    private JurisdictionRepository jurisdictionRepository;

    @Autowired
    private VotingIntervalRepository votingIntervalRepository;

    @Autowired
    private VoteRepository voteRepository;

    @Autowired
    private SongRepository songRepository;

    @Autowired
    private RaceClockService raceClock;

    @Autowired
    private VoteRecordService voteRecordService;

    // POST /api/v1/vote/submit
    // ★ ironclad: every failure path returns structured JSON {code, message}
    //   with the correct status — the frontend surfaces `message` verbatim, so
    //   a vote can never fail without a clear explanation.
    private ResponseEntity<Map<String, Object>> voteError(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(Map.of("code", code, "message", message));
    }

    @PostMapping("/submit")
    public ResponseEntity<?> submitVote(@RequestBody VoteRequest req) {
        try {
            // C6 FIX: Get userId from JWT, not from request body
            UUID authenticatedUserId = SecurityUtils.getAuthenticatedUserId();

            // Fetch full User object from authenticated userId (not req.getUserId())
            User user = userRepository.findById(authenticatedUserId).orElse(null);
            if (user == null) { // ★ ironclad: 401-adjacent state, not a 500
                return voteError(HttpStatus.UNAUTHORIZED, "USER_NOT_FOUND",
                    "We could not identify your account. Please log out and back in.");
            }

            // Visitors (joined from outside an open area) vote too: VoteService
            // files their vote under Unis itself, never under a local race.
            // Same phone check as everyone: one person, one vote.
            if (!Boolean.TRUE.equals(user.getPhoneVerified())) {
                return voteError(HttpStatus.FORBIDDEN, "PHONE_UNVERIFIED",
                    "Verify your phone number to vote.");
            }

            // ★ ironclad: missing/unknown IDs are 400s with named messages —
            //   previously unknown UUIDs threw RuntimeException → 500 → the
            //   frontend showed "Connection Failed" with no explanation.
            if (req.getGenreId() == null) {
                return voteError(HttpStatus.BAD_REQUEST, "GENRE_MISSING",
                    "This vote is missing its genre. Please close the wizard and try again.");
            }
            Genre genre = genreRepository.findById(req.getGenreId()).orElse(null);
            if (genre == null) {
                return voteError(HttpStatus.BAD_REQUEST, "GENRE_NOT_FOUND",
                    "That genre no longer exists on Unis. Please refresh and try again.");
            }

            // No jurisdiction check here: the voter doesn't pick one anymore.
            // VoteService files the vote under the deepest open race the voter
            // and the nominee share (any jurisdictionId in the request is ignored).

            if (req.getIntervalId() == null) {
                return voteError(HttpStatus.BAD_REQUEST, "INTERVAL_MISSING",
                    "This vote is missing its interval. Please close the wizard and try again.");
            }
            VotingInterval interval = votingIntervalRepository.findById(req.getIntervalId()).orElse(null);
            if (interval == null) {
                return voteError(HttpStatus.BAD_REQUEST, "INTERVAL_NOT_FOUND",
                    "That voting interval no longer exists on Unis. Please refresh and try again.");
            }

            // ★ ironclad: the SERVER stamps the vote date, on the VOTER's own
            //   clock (their home jurisdiction's timezone — RaceClockService).
            //   An 11:59 PM vote in New York counts for that New York day; at
            //   12:01 AM it is the next day and the race opens again. The client
            //   never supplies the date, so it can't be faked to dodge the
            //   one-vote-per-period rule.
            java.time.LocalDate voteDate = raceClock.todayForUser(authenticatedUserId);

            // Build Vote entity
            Vote vote = Vote.builder()
                .user(user)
                .targetType(req.getTargetType())
                .targetId(req.getTargetId())
                .genre(genre)
                .interval(interval)
                .voteDate(voteDate)
                .build();

            Vote saved = voteService.submitVote(vote);

            Map<String, Object> response = new HashMap<>();
            response.put("message", "Vote cast successfully");
            response.put("voteId", saved.getVoteId());
            if (saved.getJurisdiction() != null) {
                response.put("jurisdictionId", saved.getJurisdiction().getJurisdictionId());
                response.put("jurisdictionName", saved.getJurisdiction().getName());
            }

            return ResponseEntity.ok(response);

        } catch (VoteService.VoteRejectedException e) {
            // Already voted this period (409), nominee not in this race (403),
            // nominee gone (404), malformed vote (400). Message is user-facing.
            org.slf4j.LoggerFactory.getLogger(VoteController.class)
                .info("Vote refused code={} target={} {}", e.getCode(), req.getTargetType(), req.getTargetId());
            return voteError(e.getStatus(), e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            // Service-level validation (missing fields, eligibility re-check)
            if (e.getMessage() != null && e.getMessage().contains("not eligible")) { // ★ ironclad
                return voteError(HttpStatus.FORBIDDEN, "NOT_ELIGIBLE", e.getMessage());
            }
            return voteError(HttpStatus.BAD_REQUEST, "VOTE_INVALID", e.getMessage());
        } catch (RuntimeException e) {
            if (e.getMessage() != null && e.getMessage().contains("already cast")) {
                return voteError(HttpStatus.CONFLICT, "ALREADY_VOTED", e.getMessage());
            }
            if (e.getMessage() != null && e.getMessage().contains("not eligible")) {
                return voteError(HttpStatus.FORBIDDEN, "NOT_ELIGIBLE", e.getMessage());
            }
            // ★ ironclad: log the full stack server-side; give the user a real
            //   sentence instead of a bare 500.
            org.slf4j.LoggerFactory.getLogger(VoteController.class)
                .error("Vote submission failed unexpectedly for request {}", req, e);
            return voteError(HttpStatus.INTERNAL_SERVER_ERROR, "VOTE_FAILED",
                "Something went wrong saving your vote — it was NOT counted. Please try again in a moment.");
        }
    }

    // C6 FIX: Get eligible jurisdictions using authenticated user, not query param
    @GetMapping("/eligible-jurisdictions")
    public ResponseEntity<List<Jurisdiction>> getEligibleJurisdictions(@RequestParam(required = false) UUID userId) {
        try {
            // Use JWT userId if available, fall back to query param for backward compatibility
            UUID resolvedUserId;
            try {
                resolvedUserId = SecurityUtils.getAuthenticatedUserId();
            } catch (Exception e) {
                resolvedUserId = userId;
            }
            List<Jurisdiction> jurisdictions = voteService.getEligibleJurisdictionsForUser(resolvedUserId);
            return ResponseEntity.ok(jurisdictions);
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().build();
        }
    }

    @GetMapping("/results")
    public ResponseEntity<List<Vote>> getVoteResults(
            @RequestParam String type,
            @RequestParam(required = false) UUID jurisdictionId,
            @RequestParam(required = false) UUID genreId,
            @RequestParam(required = false) UUID intervalId) {
        List<Vote> results = voteService.getVotesByJurisdictionGenreInterval(jurisdictionId, genreId, intervalId);
        return ResponseEntity.ok(results);
    }

    @GetMapping("/total/{targetType}/{targetId}")
    public ResponseEntity<Long> getTotalVotes(@PathVariable String targetType, @PathVariable UUID targetId) {
        Long total = voteService.getTotalVotesForTarget(targetType, targetId);
        return ResponseEntity.ok(total);
    }

    @GetMapping("/votes/user/{userId}")
    public ResponseEntity<Long> getVotesCastByUser(@PathVariable UUID userId) {
        Long count = voteService.getVotesCastByUser(userId);
        return ResponseEntity.ok(count);
    }

    @GetMapping("/nominees")
    public ResponseEntity<?> getNominees(
            @RequestParam String targetType,
            @RequestParam UUID genreId,
            @RequestParam UUID jurisdictionId,
            @RequestParam UUID intervalId,
            @RequestParam(defaultValue = "20") int limit) {
        
        List<?> nominees = voteService.getNominees(targetType, genreId, jurisdictionId, intervalId, limit);
        return ResponseEntity.ok(nominees);
    }

    @GetMapping("/check-eligibility")
    public ResponseEntity<Boolean> checkEligibility(
            @RequestParam UUID userId,
            @RequestParam UUID jurisdictionId) {
        
        boolean canVote = voteService.canUserVoteInJurisdiction(userId, jurisdictionId);
        return ResponseEntity.ok(canVote);
    }

    @GetMapping("/leaderboards")
    public ResponseEntity<List<LeaderboardDto>> getLeaderboards(
        @RequestParam UUID jurisdictionId,
        @RequestParam UUID genreId,
        @RequestParam String targetType,
        @RequestParam UUID intervalId,
        @RequestParam(defaultValue = "50") int limit,
        @RequestParam(required = false) boolean playsOnly) {
        List<LeaderboardDto> leaderboard = voteService.getLeaderboard(targetType, genreId, jurisdictionId, intervalId, limit);
        return ResponseEntity.ok(leaderboard);
    }

    @PostMapping("/awards/compute")
    public ResponseEntity<String> computeAwards(
        @RequestParam UUID intervalId,
        @RequestParam UUID jurisdictionId,
        @RequestParam UUID genreId,
        @RequestParam(required = false) LocalDate date) {
        // Defaults to yesterday on New York's clock. A period still running
        // anywhere in the race is refused by AwardService.
        LocalDate cronDate = date != null ? date : raceClock.today(RaceClockService.DEFAULT_ZONE).minusDays(1);
        awardService.computeForInterval(intervalId, jurisdictionId, genreId, cronDate);
        return ResponseEntity.ok("Computed for " + cronDate);
    }

    // GET /api/v1/vote/history — already uses Authentication correctly, no C6 change needed
    @GetMapping("/history")
    public ResponseEntity<List<VoteHistoryDto>> getVoteHistory(
            Authentication auth,
            @RequestParam(defaultValue = "50") int limit) {

        // The signed-in user's id comes from the token (no lookup by email).
        UUID userId = SecurityUtils.getAuthenticatedUserId();
        int pageSize = Math.max(1, Math.min(limit, 100));

        // Only the newest `limit` votes, and their songs and artists in one
        // batch each (it used to load every vote ever cast, then look up each
        // nominee one by one).
        List<Vote> votes = voteRepository.findRecentByUser(userId,
            org.springframework.data.domain.PageRequest.of(0, pageSize));
        List<UUID> songIds = new ArrayList<>();
        List<UUID> artistIds = new ArrayList<>();
        for (Vote vote : votes) {
            if ("song".equalsIgnoreCase(vote.getTargetType())) songIds.add(vote.getTargetId());
            else if ("artist".equalsIgnoreCase(vote.getTargetType())) artistIds.add(vote.getTargetId());
        }
        Map<UUID, Song> songs = new HashMap<>();
        for (Song s : songRepository.findAllById(songIds)) songs.put(s.getSongId(), s);
        Map<UUID, User> artists = new HashMap<>();
        for (User u : userRepository.findAllById(artistIds)) artists.put(u.getUserId(), u);

        List<VoteHistoryDto> history = new ArrayList<>();
        int count = 0;

        for (Vote vote : votes) {
            if (count >= limit) break;

            String nomineeName = "Unknown";
            String nomineeImage = null;

            if ("song".equalsIgnoreCase(vote.getTargetType())) {
                Song song = songs.get(vote.getTargetId());
                if (song != null) {
                    nomineeName = song.getTitle();
                    nomineeImage = song.getArtworkUrl();
                }
            } else if ("artist".equalsIgnoreCase(vote.getTargetType())) {
                User artist = artists.get(vote.getTargetId());
                if (artist != null) {
                    nomineeName = artist.shownName();
                    nomineeImage = artist.getPhotoUrl();
                }
            }

            String intervalName = vote.getInterval() != null
                ? vote.getInterval().getName()
                : "day";

            VoteHistoryDto dto = VoteHistoryDto.builder()
                .voteId(vote.getVoteId())
                .targetType(vote.getTargetType())
                .targetId(vote.getTargetId())
                .nomineeName(nomineeName)
                .nomineeImage(nomineeImage)
                .voteDate(vote.getVoteDate())
                .interval(intervalName)
                .jurisdictionId(vote.getJurisdiction() != null
                    ? vote.getJurisdiction().getJurisdictionId()
                    : null)
                .build();

            history.add(dto);
            count++;
        }

        return ResponseEntity.ok(history);
    }

    // GET /api/v1/vote/record — the Votes tab on the voter's own page: votes
    // cast, how many of the picks won, and the newest picks. Signed in only.
    @GetMapping("/record")
    public ResponseEntity<Map<String, Object>> getVoteRecord() {
        return ResponseEntity.ok(voteRecordService.record(SecurityUtils.getAuthenticatedUserId()));
    }

    // GET /api/v1/vote/ballot — the Vote tab's "Your ballot" (Dec 2026).
    // For each interval: the period that's open right now on the voter's own
    // clock, and every vote they already cast in it (artist or song, any
    // genre). One vote per category per period is the rule VoteService
    // enforces; this lets the page show which of those are still open.
    // Signed in only (anyRequest().authenticated()).
    @GetMapping("/ballot")
    public ResponseEntity<List<Map<String, Object>>> getBallot() {
        UUID userId = SecurityUtils.getAuthenticatedUserId();
        LocalDate today = raceClock.todayForUser(userId);

        List<Map<String, Object>> out = new ArrayList<>();
        for (VotingInterval interval : votingIntervalRepository.findAll()) {
            LocalDate[] period = RaceClockService.periodContaining(interval.getName(), today);
            List<Vote> votes = voteRepository.findUserVotesInPeriod(
                userId, interval.getIntervalId(), period[0], period[1]);

            List<UUID> songIds = new ArrayList<>();
            List<UUID> artistIds = new ArrayList<>();
            for (Vote v : votes) {
                if ("song".equalsIgnoreCase(v.getTargetType())) songIds.add(v.getTargetId());
                else artistIds.add(v.getTargetId());
            }
            // Name and picture of each pick. Artists go by the name people see
            // (display name if set), like everywhere else in the app.
            Map<UUID, String> names = new HashMap<>();
            Map<UUID, String> pictures = new HashMap<>();
            for (Song s : songRepository.findAllById(songIds)) {
                names.put(s.getSongId(), s.getTitle());
                pictures.put(s.getSongId(), s.getArtworkUrl());
            }
            for (User u : userRepository.findAllById(artistIds)) {
                names.put(u.getUserId(), u.shownName());
                pictures.put(u.getUserId(), u.getPhotoUrl());
            }

            List<Map<String, Object>> cast = new ArrayList<>();
            for (Vote v : votes) {
                Map<String, Object> row = new HashMap<>();
                row.put("targetType", v.getTargetType());
                row.put("targetId", v.getTargetId());
                row.put("genreId", v.getGenre() != null ? v.getGenre().getGenreId() : null);
                row.put("nomineeName", names.getOrDefault(v.getTargetId(), "Unknown"));
                row.put("nomineeArtworkUrl", pictures.get(v.getTargetId()));
                row.put("voteDate", v.getVoteDate());
                cast.add(row);
            }

            Map<String, Object> entry = new HashMap<>();
            entry.put("interval", interval.getName());
            entry.put("intervalId", interval.getIntervalId());
            entry.put("periodStart", period[0]);
            entry.put("periodEnd", period[1]);
            entry.put("votes", cast);
            out.add(entry);
        }
        return ResponseEntity.ok(out);
    }
}
