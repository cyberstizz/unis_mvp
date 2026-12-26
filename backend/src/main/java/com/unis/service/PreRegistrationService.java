package com.unis.service;

import com.unis.dto.PreRegistrationRequest;
import com.unis.dto.PreRegistrationResponse;
import com.unis.entity.PreRegistration;
import com.unis.repository.PreRegistrationRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class PreRegistrationService {

    @Autowired
    private PreRegistrationRepository preRegRepo;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Autowired
    private ReferralCodeService referralCodeService;

    /**
     * How many sign-ups any area needs before it can open: the same number
     * everywhere. The one copy of this rule on the server; the web app's copy is
     * utils/waitlistCount.js.
     */
    public static final int OPENS_AT = 1000;

    /** Below this, no public answer gives the count. The pages say "Under 100". */
    public static final int SHOWN_FROM = 100;

    /** The count as the public may see it: null until it reaches SHOWN_FROM. */
    public static Long publicCount(long count) {
        return count >= SHOWN_FROM ? count : null;
    }

    /** Share of the way to opening, 0 to 100 with one decimal. */
    private static double percentOf(long count) {
        return Math.min(100.0, Math.round((count * 1000.0) / OPENS_AT) / 10.0);
    }

    // ─── Register ───
    @Transactional
    public PreRegistrationResponse register(PreRegistrationRequest req) {
        // Validate uniqueness
        if (preRegRepo.existsByEmail(req.getEmail().toLowerCase().trim())) {
            throw new IllegalArgumentException(
                "This email is already on the waitlist. Sign in with it to come in.");
        }
        if (preRegRepo.existsByUsername(req.getUsername().toLowerCase().trim())) {
            throw new IllegalArgumentException("Username already taken");
        }
        // Names held by full accounts (live or deleted — usernames are reserved
        // forever) are taken too, unless it's the same person's email.
        Boolean heldByAccount = jdbcTemplate.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM users WHERE lower(username) = lower(?) AND lower(email) <> lower(?))",
            Boolean.class, req.getUsername().trim(), req.getEmail().trim());
        if (Boolean.TRUE.equals(heldByAccount)) {
            throw new IllegalArgumentException("Username already taken");
        }

        // A referral code is required: everyone hears about Unis from someone,
        // and that person gets the credit. Any code works: someone else on the
        // waitlist, a member's code, or a short code like HARLEM.
        String rawCode = req.getReferredByCode() == null ? "" : req.getReferredByCode().trim();
        if (rawCode.isEmpty()) {
            throw new IllegalArgumentException(
                "A referral code is required. Ask the person who told you about Unis for theirs.");
        }
        ReferralCodeService.Holder referrer = referralCodeService.lookup(rawCode, req.getEmail())
            .orElseThrow(() -> new IllegalArgumentException(
                "That referral code isn't valid. Check it with the person who gave it to you."));

        // Build entity
        PreRegistration entity = new PreRegistration();
        entity.setEmail(req.getEmail().toLowerCase().trim());
        entity.setUsername(req.getUsername().toLowerCase().trim());
        entity.setPasswordHash(passwordEncoder.encode(req.getPassword()));
        entity.setDisplayName(req.getDisplayName() != null ? req.getDisplayName().trim() : req.getUsername().trim());
        entity.setUserType(req.getUserType() != null ? req.getUserType().toUpperCase() : "LISTENER");
        entity.setStateCode(req.getStateCode().toUpperCase().trim());
        entity.setStateName(req.getStateName().trim());

        // If "Other" was selected, use freetext as the metro region
        String metro = req.getMetroRegion().trim();
        if ("Other".equalsIgnoreCase(metro) && req.getCityFreetext() != null) {
            entity.setMetroRegion(req.getCityFreetext().trim());
            entity.setCityFreetext(req.getCityFreetext().trim());
        } else {
            entity.setMetroRegion(metro);
        }

        entity.setZipCode(req.getZipCode());
        entity.setReferredBy(referrer.code());

        // Generate unique referral code: UNIS-XXXXXX
        entity.setReferralCode(generateUniqueReferralCode());

        PreRegistration saved = preRegRepo.save(entity);
        return toResponse(saved);
    }

    // ─── Lookup by referral code (for validation) ───
    public Optional<PreRegistrationResponse> findByReferralCode(String code) {
        return preRegRepo.findByReferralCode(code.toUpperCase().trim()).map(this::toResponse);
    }

    /** Who a code would credit on the waitlist form: anyone on the waitlist, a member, or a short code. */
    public Optional<ReferralCodeService.Holder> checkCode(String code) {
        return referralCodeService.lookup(code, null);
    }

    // ─── Region progress for a specific state+metro (public) ───
    public Map<String, Object> getRegionProgress(String stateCode, String metroRegion) {
        long count = preRegRepo.countByStateCodeAndMetroRegion(stateCode, metroRegion);
        Long shown = publicCount(count);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("stateCode", stateCode);
        result.put("metroRegion", metroRegion);
        result.put("signupCount", shown);           // null: "Under 100"
        result.put("shownFrom", SHOWN_FROM);
        result.put("threshold", OPENS_AT);
        result.put("progressPercent", shown == null ? null : percentOf(count));
        result.put("readyToActivate", count >= OPENS_AT);
        return result;
    }

    // ─── Admin: full waitlist overview ───
    public Map<String, Object> getWaitlistOverview() {
        Map<String, Object> overview = new LinkedHashMap<>();

        long total = preRegRepo.count();
        long pending = preRegRepo.countByConverted(false);
        long converted = preRegRepo.countByConverted(true);
        long artists = preRegRepo.countByUserType("ARTIST");
        long listeners = preRegRepo.countByUserType("LISTENER");
        long today = preRegRepo.countSignupsToday(LocalDate.now().atStartOfDay());

        overview.put("totalPreRegistrations", total);
        overview.put("totalPending", pending);
        overview.put("totalConverted", converted);
        overview.put("totalArtists", artists);
        overview.put("totalListeners", listeners);
        overview.put("signupsToday", today);

        // Top regions
        List<Object[]> topRegions = preRegRepo.findTopRegions();
        List<Map<String, Object>> regionList = topRegions.stream().map(row -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("stateCode", row[0]);
            m.put("stateName", row[1]);
            m.put("metroRegion", row[2]);
            m.put("count", ((Number) row[3]).longValue());
            long cnt = ((Number) row[3]).longValue();
            m.put("threshold", OPENS_AT);
            m.put("progressPercent", Math.round((cnt * 1000.0) / OPENS_AT) / 10.0);
            return m;
        }).collect(Collectors.toList());
        overview.put("topRegions", regionList);

        // State counts (for heatmap)
        List<Object[]> stateCounts = preRegRepo.findCountsByState();
        Map<String, Long> stateMap = new LinkedHashMap<>();
        for (Object[] row : stateCounts) {
            stateMap.put((String) row[0], ((Number) row[1]).longValue());
        }
        overview.put("signupsByState", stateMap);

        // Top referrers
        List<Object[]> topRefs = preRegRepo.findTopReferrers();
        List<Map<String, Object>> refList = topRefs.stream().map(row -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("username", row[0]);
            m.put("referralCode", row[1]);
            m.put("stateCode", row[2]);
            m.put("metroRegion", row[3]);
            m.put("referralCount", ((Number) row[4]).longValue());
            return m;
        }).collect(Collectors.toList());
        overview.put("topReferrers", refList);

        return overview;
    }

    // ─── Admin: daily signup trend ───
    public Map<String, Long> getWaitlistDailySignups(int days) {
        LocalDateTime since = LocalDate.now().minusDays(days).atStartOfDay();
        List<Object[]> rows = preRegRepo.findDailySignups(since);
        Map<String, Long> result = new LinkedHashMap<>();
        for (Object[] row : rows) {
            result.put(row[0].toString(), ((Number) row[1]).longValue());
        }
        return result;
    }

    // ─── Referral code generation ───
    private static final String CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; // no I/O/0/1
    private static final SecureRandom RANDOM = new SecureRandom();

    private String generateUniqueReferralCode() {
        for (int attempt = 0; attempt < 20; attempt++) {
            StringBuilder sb = new StringBuilder("UNIS-");
            for (int i = 0; i < 6; i++) {
                sb.append(CODE_CHARS.charAt(RANDOM.nextInt(CODE_CHARS.length())));
            }
            String code = sb.toString();
            // Unique on the waitlist, and not already a member's or short code,
            // since the person keeps this code when they make an account.
            if (!preRegRepo.existsByReferralCode(code) && referralCodeService.isFreeForMember(code)) {
                return code;
            }
        }
        throw new RuntimeException("Failed to generate unique referral code after 20 attempts");
    }

    // ─── Entity → Response DTO ───
    private PreRegistrationResponse toResponse(PreRegistration entity) {
        PreRegistrationResponse r = new PreRegistrationResponse();
        r.setId(entity.getId());
        r.setUsername(entity.getUsername());
        r.setDisplayName(entity.getDisplayName());
        r.setEmail(entity.getEmail());
        r.setUserType(entity.getUserType());
        r.setStateCode(entity.getStateCode());
        r.setStateName(entity.getStateName());
        r.setMetroRegion(entity.getMetroRegion());
        r.setReferralCode(entity.getReferralCode());
        r.setReferredBy(entity.getReferredBy());
        r.setConverted(entity.getConverted());
        r.setCreatedAt(entity.getCreatedAt());

        // Attach region progress
        long count = preRegRepo.countByStateCodeAndMetroRegion(entity.getStateCode(), entity.getMetroRegion());
        Long shown = publicCount(count);
        r.setRegionSignupCount(shown);
        r.setRegionThreshold(OPENS_AT);
        r.setRegionProgressPercent(shown == null ? null : percentOf(count));

        return r;
    }
}