package com.unis.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Which Unis area a ZIP code is in, for the waitlist.
 *
 * <p>resources/zips.csv holds one line per ZIP: {@code 12601|NY|Poughkeepsie}.
 * New York, Texas and Georgia use their final Unis area names (New York's match
 * the jurisdictions table, V2026_12n). Other states hold the post office's city
 * until their areas are named; the ZIP is saved with every sign-up, so those
 * can be regrouped then.
 */
@Service
public class ZipPlaces {

    /** {@code open} is true when people there can join as residents today (Harlem). */
    public record Place(String zipCode, String stateCode, String stateName, String name, boolean open) {}

    private static final Map<String, String> STATES = Map.ofEntries(
        Map.entry("AL", "Alabama"),
        Map.entry("AK", "Alaska"),
        Map.entry("AZ", "Arizona"),
        Map.entry("AR", "Arkansas"),
        Map.entry("CA", "California"),
        Map.entry("CO", "Colorado"),
        Map.entry("CT", "Connecticut"),
        Map.entry("DE", "Delaware"),
        Map.entry("DC", "Washington DC"),
        Map.entry("FL", "Florida"),
        Map.entry("GA", "Georgia"),
        Map.entry("HI", "Hawaii"),
        Map.entry("ID", "Idaho"),
        Map.entry("IL", "Illinois"),
        Map.entry("IN", "Indiana"),
        Map.entry("IA", "Iowa"),
        Map.entry("KS", "Kansas"),
        Map.entry("KY", "Kentucky"),
        Map.entry("LA", "Louisiana"),
        Map.entry("ME", "Maine"),
        Map.entry("MD", "Maryland"),
        Map.entry("MA", "Massachusetts"),
        Map.entry("MI", "Michigan"),
        Map.entry("MN", "Minnesota"),
        Map.entry("MS", "Mississippi"),
        Map.entry("MO", "Missouri"),
        Map.entry("MT", "Montana"),
        Map.entry("NE", "Nebraska"),
        Map.entry("NV", "Nevada"),
        Map.entry("NH", "New Hampshire"),
        Map.entry("NJ", "New Jersey"),
        Map.entry("NM", "New Mexico"),
        Map.entry("NY", "New York"),
        Map.entry("NC", "North Carolina"),
        Map.entry("ND", "North Dakota"),
        Map.entry("OH", "Ohio"),
        Map.entry("OK", "Oklahoma"),
        Map.entry("OR", "Oregon"),
        Map.entry("PA", "Pennsylvania"),
        Map.entry("PR", "Puerto Rico"),
        Map.entry("RI", "Rhode Island"),
        Map.entry("SC", "South Carolina"),
        Map.entry("SD", "South Dakota"),
        Map.entry("TN", "Tennessee"),
        Map.entry("TX", "Texas"),
        Map.entry("UT", "Utah"),
        Map.entry("VT", "Vermont"),
        Map.entry("VA", "Virginia"),
        Map.entry("WA", "Washington"),
        Map.entry("WV", "West Virginia"),
        Map.entry("WI", "Wisconsin"),
        Map.entry("WY", "Wyoming")
    );

    private static final class Holder {
        static final Map<String, String[]> BY_ZIP = load();
    }

    private final JdbcTemplate jdbc;

    public ZipPlaces(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Place> find(String rawZip) {
        String zip = com.unis.util.HarlemZips.clean(rawZip);
        if (zip == null) return Optional.empty();
        String[] hit = Holder.BY_ZIP.get(zip);
        if (hit == null && zip.matches("00[679]\\d\\d")) hit = new String[] {"PR", "Puerto Rico"};
        if (hit == null) return Optional.empty();
        String state = STATES.get(hit[0]);
        if (state == null) return Optional.empty();
        return Optional.of(new Place(zip, hit[0], state, hit[1], isOpen(state, hit[1])));
    }

    /** By state too: Montana and Georgia each have a town called Harlem. */
    private boolean isOpen(String stateName, String area) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM jurisdictions j "
          + "JOIN jurisdictions s ON j.path LIKE '%' || s.jurisdiction_id::text || '%' "
          + "WHERE j.voting_enabled = TRUE AND lower(j.name) = lower(?) AND s.name = ?)",
            Boolean.class, area, stateName));
    }

    /**
     * The way down the map to a place: its state first, the place itself last,
     * each { jurisdictionId, name }. Only the state when the map has no such area
     * yet, and empty when it doesn't have the state either.
     */
    public List<Map<String, Object>> chain(Place place) {
        List<Map<String, Object>> way = jdbc.query(
            "SELECT a.jurisdiction_id, a.name FROM jurisdictions a "
          + "JOIN (SELECT j.path FROM jurisdictions j "
          + "      JOIN jurisdictions s ON j.path LIKE '%' || s.jurisdiction_id::text || '%' "
          + "      WHERE lower(j.name) = lower(?) AND s.name = ? AND j.jurisdiction_id <> s.jurisdiction_id "
          + "      ORDER BY j.depth LIMIT 1) t ON t.path LIKE '%' || a.jurisdiction_id::text || '%' "
          + "WHERE a.parent_jurisdiction_id IS NOT NULL ORDER BY a.depth",
            (rs, i) -> step(rs.getString(1), rs.getString(2)), place.name(), place.stateName());
        if (!way.isEmpty()) return way;
        return jdbc.query(
            "SELECT s.jurisdiction_id, s.name FROM jurisdictions s "
          + "JOIN jurisdictions u ON u.jurisdiction_id = s.parent_jurisdiction_id "
          + "WHERE u.parent_jurisdiction_id IS NULL AND s.name = ? LIMIT 1",
            (rs, i) -> step(rs.getString(1), rs.getString(2)), place.stateName());
    }

    private static Map<String, Object> step(String id, String name) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("jurisdictionId", id);
        m.put("name", name);
        return m;
    }

    private static Map<String, String[]> load() {
        Map<String, String[]> all = new HashMap<>(60000);
        try (InputStream in = ZipPlaces.class.getResourceAsStream("/zips.csv")) {
            if (in == null) throw new IllegalStateException("zips.csv is missing from the build");
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                String[] p = line.trim().split("\\|", 3);
                if (p.length == 3) all.put(p[0], new String[] {p[1], p[2]});
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return all;
    }
}
