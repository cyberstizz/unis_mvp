package com.unis.controller;

import com.unis.service.LyricSearchService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Find a song by a line of its lyrics.
 *
 *   GET /api/v1/search/lyrics?q=keep the lights on&jurisdictionId=…&limit=8
 *
 * Public, like the rest of /api/v1/search/** (SecurityConfig already lets
 * GETs under that path through, so nothing there changes). Fewer than 3
 * words returns an empty list. See LyricSearchService for the rules.
 */
@RestController
@RequestMapping("/api/v1/search")
public class LyricSearchController {

    private final LyricSearchService lyricSearch;

    public LyricSearchController(LyricSearchService lyricSearch) {
        this.lyricSearch = lyricSearch;
    }

    @GetMapping("/lyrics")
    public ResponseEntity<List<LyricSearchService.LyricMatch>> lyrics(
            @RequestParam(value = "q", required = false, defaultValue = "") String q,
            @RequestParam(value = "jurisdictionId", required = false) UUID jurisdictionId,
            @RequestParam(value = "limit", defaultValue = "8") int limit) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(lyricSearch.search(q, jurisdictionId, limit));
    }
}
