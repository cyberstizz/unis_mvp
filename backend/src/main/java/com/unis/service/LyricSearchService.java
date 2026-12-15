package com.unis.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Find a song by a line of its lyrics (GET /api/v1/search/lyrics).
 *
 * Kept apart from SearchService and the search_all / search_suggestions
 * functions on purpose: nothing about title, artist or place search changes.
 * The web asks for lyric matches separately and shows them in their own
 * "From the lyrics" section, under the normal results.
 *
 * Matching (needs sql/V2026_12f__lyric_search.sql):
 *   • Both sides go through the same clean-up: lower case, apostrophes
 *     dropped, other punctuation and line breaks turned into one space
 *     (unis_lyric_norm in SQL, norm() here). So "corner store still open"
 *     finds "Corner store, still open" and a phrase can run across two lines.
 *   • 3 or more words, Spotify's rule, so short searches stay about names.
 *   • The phrase must start at the start of a word; the last word may be
 *     unfinished, so results keep up while someone is still typing.
 *   • Only live songs by live accounts; optionally inside one jurisdiction
 *     and the places under it (Discover's scope).
 *
 * Each match comes back with the line it was found in (two lines at most,
 * joined with " / ") and where the typed words sit in that line, so the
 * web can underline them.
 */
@Service
public class LyricSearchService {

    private static final Logger log = LoggerFactory.getLogger(LyricSearchService.class);

    public static final int MIN_WORDS = 3;
    private static final int MAX_QUERY_CHARS = 200;
    private static final int MAX_LIMIT = 30;
    private static final int MAX_LINE_CHARS = 160;

    public record LyricMatch(
            UUID songId,
            String title,
            UUID artistId,
            String artistName,
            String artworkUrl,
            String jurisdiction,
            String line,
            int matchStart,
            int matchEnd) {}

    private static final String SELECT =
            "SELECT s.song_id, s.title, s.artwork_url, s.lyrics, s.artist_id, COALESCE(NULLIF(trim(u.display_name), ''), u.username) AS username, jj.name AS jname "
          + "FROM songs s "
          + "JOIN users u ON u.user_id = s.artist_id AND u.deleted_at IS NULL "
          + "LEFT JOIN jurisdictions jj ON jj.jurisdiction_id = s.jurisdiction_id "
          + "WHERE s.deleted_at IS NULL AND s.lyrics IS NOT NULL "
          + "  AND unis_lyric_norm(s.lyrics) LIKE :like "
          + "  AND (' ' || unis_lyric_norm(s.lyrics)) LIKE :likeWord ";

    private static final String ORDER = "ORDER BY s.score DESC NULLS LAST, s.created_at DESC LIMIT :limit";

    private static final String SQL_ALL = SELECT + ORDER;

    private static final String SQL_SCOPED =
            "WITH RECURSIVE tree AS ( "
          + "  SELECT jurisdiction_id FROM jurisdictions WHERE jurisdiction_id = :jid "
          + "  UNION ALL "
          + "  SELECT j.jurisdiction_id FROM jurisdictions j JOIN tree t ON j.parent_jurisdiction_id = t.jurisdiction_id "
          + ") "
          + SELECT
          + "  AND s.jurisdiction_id IN (SELECT jurisdiction_id FROM tree) "
          + ORDER;

    private final NamedParameterJdbcTemplate jdbc;

    public LyricSearchService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<LyricMatch> search(String query, UUID jurisdictionId, int limit) {
        String q = norm(query == null ? "" : query.length() > MAX_QUERY_CHARS ? query.substring(0, MAX_QUERY_CHARS) : query);
        if (q.isEmpty() || q.split(" ").length < MIN_WORDS) return Collections.emptyList();
        int lim = Math.max(1, Math.min(limit, MAX_LIMIT));

        MapSqlParameterSource p = new MapSqlParameterSource()
                .addValue("like", "%" + q + "%")
                .addValue("likeWord", "% " + q + "%")
                .addValue("limit", lim);
        if (jurisdictionId != null) p.addValue("jid", jurisdictionId);

        List<LyricMatch> out = new ArrayList<>();
        try {
            jdbc.query(jurisdictionId == null ? SQL_ALL : SQL_SCOPED, p, rs -> {
                Snippet sn = snippet(rs.getString("lyrics"), q);
                out.add(new LyricMatch(
                        UUID.fromString(rs.getString("song_id")),
                        rs.getString("title"),
                        UUID.fromString(rs.getString("artist_id")),
                        rs.getString("username"),
                        rs.getString("artwork_url"),
                        rs.getString("jname"),
                        sn.line, sn.start, sn.end));
            });
        } catch (Exception e) {
            // Most likely the SQL file hasn't been run yet. Lyric matches are an
            // extra on top of normal search, so fail quietly with none.
            log.warn("[LyricSearch] action=search status=fail reason={}", e.getMessage());
            return Collections.emptyList();
        }
        log.debug("[LyricSearch] action=search words={} scoped={} results={}", q.split(" ").length, jurisdictionId != null, out.size());
        return out;
    }

    // ── Clean-up, identical to unis_lyric_norm() in the SQL file ──

    private static boolean isApostrophe(char c) {
        return c == '\'' || c == '’' || c == '`';
    }

    /** Lower case, apostrophes dropped, other runs of non-letters/digits → one space, trimmed. */
    static String norm(String text) {
        StringBuilder b = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = Character.toLowerCase(text.charAt(i));
            if (isApostrophe(c)) continue;
            if (Character.isLetterOrDigit(c)) b.append(c);
            else if (b.length() > 0 && b.charAt(b.length() - 1) != ' ') b.append(' ');
        }
        int n = b.length();
        if (n > 0 && b.charAt(n - 1) == ' ') b.setLength(n - 1);
        return b.toString();
    }

    /** norm(text), plus for each kept character the index it came from in text. */
    private static String normWithMap(String text, List<Integer> map) {
        StringBuilder b = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = Character.toLowerCase(text.charAt(i));
            if (isApostrophe(c)) continue;
            if (Character.isLetterOrDigit(c)) { b.append(c); map.add(i); }
            else if (b.length() > 0 && b.charAt(b.length() - 1) != ' ') { b.append(' '); map.add(i); }
        }
        int n = b.length();
        if (n > 0 && b.charAt(n - 1) == ' ') { b.setLength(n - 1); map.remove(map.size() - 1); }
        return b.toString();
    }

    // ── The line to show ──

    record Snippet(String line, int start, int end) {}

    /**
     * The lyric line(s) the phrase was found in: the first line it touches and
     * at most the one after, joined with " / ", with the phrase's position in
     * that text. If the phrase can't be placed (shouldn't happen), the line
     * sharing the most words with it, unmarked.
     */
    static Snippet snippet(String lyrics, String q) {
        List<String> lines = new ArrayList<>();
        for (String raw : String.valueOf(lyrics).replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String t = raw.trim();
            if (!t.isEmpty() && !norm(t).isEmpty()) lines.add(t);
        }
        if (lines.isEmpty()) return new Snippet("", 0, 0);

        // Where each line starts in the joined clean text.
        StringBuilder joined = new StringBuilder();
        int[] starts = new int[lines.size()];
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) joined.append(' ');
            starts[i] = joined.length();
            joined.append(norm(lines.get(i)));
        }
        int at = (" " + joined).indexOf(" " + q);
        if (at < 0) return bestLine(lines, q);

        int first = lineAt(starts, at);
        int last = lineAt(starts, Math.min(joined.length() - 1, at + q.length() - 1));
        String text = String.join(" / ", lines.subList(first, Math.min(last, first + 1) + 1));

        // The clean form of "A / B" is exactly the joined clean text from line
        // A on, so the phrase sits at the same offset in both.
        List<Integer> map = new ArrayList<>();
        String nText = normWithMap(text, map);
        int pIn = at - starts[first];
        if (map.isEmpty() || pIn < 0 || pIn >= map.size()) return trim(text, 0, 0);
        int s = map.get(pIn);
        int endNorm = pIn + q.length() - 1;
        // A phrase running past the two lines shown is marked to the end.
        int e = endNorm < nText.length() ? map.get(endNorm) + 1 : text.length();
        return trim(text, s, e);
    }

    private static int lineAt(int[] starts, int pos) {
        int i = 0;
        while (i + 1 < starts.length && starts[i + 1] <= pos) i++;
        return i;
    }

    private static Snippet bestLine(List<String> lines, String q) {
        String[] words = q.split(" ");
        String best = lines.get(0);
        int bestScore = -1;
        for (String l : lines) {
            String nl = " " + norm(l) + " ";
            int score = 0;
            for (String w : words) if (nl.contains(" " + w)) score++;
            if (score > bestScore) { bestScore = score; best = l; }
        }
        return trim(best, 0, 0);
    }

    /** Very long lines are cut around the match with "…", indices moved to suit. */
    private static Snippet trim(String text, int s, int e) {
        if (text.length() <= MAX_LINE_CHARS) return new Snippet(text, s, e);
        int from = Math.max(0, Math.min(s - 40, text.length() - MAX_LINE_CHARS));
        int to = Math.min(text.length(), from + MAX_LINE_CHARS);
        String cut = (from > 0 ? "…" : "") + text.substring(from, to) + (to < text.length() ? "…" : "");
        int shift = (from > 0 ? 1 : 0) - from;
        int ns = Math.max(0, Math.min(cut.length(), s + shift));
        int ne = Math.max(ns, Math.min(cut.length(), e + shift));
        if (s == 0 && e == 0) { ns = 0; ne = 0; }
        return new Snippet(cut, ns, ne);
    }
}
