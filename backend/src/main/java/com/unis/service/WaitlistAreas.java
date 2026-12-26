package com.unis.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The waitlist's sign-up counts laid over the map, for the public /waitlist page.
 *
 * <p>Every count under PreRegistrationService.SHOWN_FROM (100) is left out, so
 * the page can only say "Under 100". The admin page has the exact numbers.
 *
 * <p>Worked out at most once a minute, however many people have the page open.
 */
@Service
public class WaitlistAreas {

    private static final long FRESH_MS = 60_000;
    private static final int CLOSEST = 10;

    private record Node(String id, String name, String parentId, boolean open) {}

    private final JdbcTemplate jdbc;
    private volatile Map<String, Object> last;
    private volatile long lastAt;

    public WaitlistAreas(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * {
     *   opensAt: 1000, shownFrom: 100,
     *   total:   everyone on the waitlist, or null under 100,
     *   counts:  { jurisdictionId: sign-ups in it and everything inside it },
     *   best:    { jurisdictionId: sign-ups in its fullest single area },
     *   states:  { "Texas": sign-ups in its fullest single area },
     *   closest: [{ jurisdictionId, name, inside, count }] the areas nearest to
     *            opening, most first. jurisdictionId is null for an area the map
     *            doesn't have yet.
     * }
     */
    public Map<String, Object> snapshot() {
        Map<String, Object> now = last;
        if (now != null && System.currentTimeMillis() - lastAt < FRESH_MS) return now;
        synchronized (this) {
            if (last == null || System.currentTimeMillis() - lastAt >= FRESH_MS) {
                last = build();
                lastAt = System.currentTimeMillis();
            }
            return last;
        }
    }

    private Map<String, Object> build() {
        Map<String, Node> byId = new HashMap<>();
        Map<String, List<Node>> byName = new HashMap<>();
        jdbc.query("SELECT jurisdiction_id, name, parent_jurisdiction_id, voting_enabled FROM jurisdictions", rs -> {
            Node n = new Node(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBoolean(4));
            byId.put(n.id(), n);
            byName.computeIfAbsent(key(n.name()), k -> new ArrayList<>()).add(n);
        });

        Map<String, Long> counts = new HashMap<>();
        Map<String, Long> best = new HashMap<>();
        Map<String, Long> states = new HashMap<>();
        List<Map<String, Object>> closest = new ArrayList<>();
        long[] total = {0};

        jdbc.query("SELECT state_name, metro_region, COUNT(*) FROM pre_registrations GROUP BY state_name, metro_region", rs -> {
            String state = rs.getString(1);
            String area = rs.getString(2);
            long n = rs.getLong(3);
            total[0] += n;
            if (state != null) states.merge(state, n, Long::max);

            Node at = areaIn(byId, byName, state, area);
            boolean mapped = at != null;
            if (at == null) at = stateNode(byId, byName, state); // still counts for its state
            if (n >= PreRegistrationService.SHOWN_FROM && !(mapped && at.open())) {
                Node parent = mapped ? byId.get(at.parentId()) : null;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("jurisdictionId", mapped ? at.id() : null);
                m.put("name", mapped ? at.name() : area);
                m.put("inside", parent != null ? parent.name() : state);
                m.put("count", n);
                closest.add(m);
            }
            // Up the map, stopping below Unis itself.
            for (Node up = at; up != null && up.parentId() != null; up = byId.get(up.parentId())) {
                counts.merge(up.id(), n, Long::sum);
                best.merge(up.id(), n, Long::max);
            }
        });

        closest.sort(Comparator.comparingLong((Map<String, Object> m) -> (Long) m.get("count")).reversed());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("opensAt", PreRegistrationService.OPENS_AT);
        out.put("shownFrom", PreRegistrationService.SHOWN_FROM);
        out.put("total", PreRegistrationService.publicCount(total[0]));
        out.put("counts", shown(counts));
        out.put("best", shown(best));
        out.put("states", shown(states));
        out.put("closest", new ArrayList<>(closest.subList(0, Math.min(CLOSEST, closest.size()))));
        return out;
    }

    private static Map<String, Long> shown(Map<String, Long> all) {
        Map<String, Long> out = new HashMap<>();
        all.forEach((k, n) -> { if (n >= PreRegistrationService.SHOWN_FROM) out.put(k, n); });
        return out;
    }

    /** The area with this name inside this state, or null. */
    private static Node areaIn(Map<String, Node> byId, Map<String, List<Node>> byName, String state, String area) {
        for (Node n : byName.getOrDefault(key(area), List.of())) {
            for (Node up = byId.get(n.parentId()); up != null; up = byId.get(up.parentId())) {
                if (key(up.name()).equals(key(state))) return n;
            }
        }
        return null;
    }

    private static Node stateNode(Map<String, Node> byId, Map<String, List<Node>> byName, String state) {
        for (Node n : byName.getOrDefault(key(state), List.of())) {
            Node up = byId.get(n.parentId());
            if (up != null && up.parentId() == null) return n;
        }
        return null;
    }

    private static String key(String s) {
        return s == null ? "" : s.trim().toLowerCase();
    }
}
