package com.unis.controller;

import com.unis.service.ArtistRacesService;
import com.unis.service.RaceClockService;
import com.unis.util.SecurityUtils;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The dashboard's Races tab. Only the artist may read their own. */
@RestController
@RequestMapping("/api/v1/artist-analytics")
public class ArtistRacesController {

    private final ArtistRacesService races;
    private final RaceClockService raceClock;

    public ArtistRacesController(ArtistRacesService races, RaceClockService raceClock) {
        this.races = races;
        this.raceClock = raceClock;
    }

    /** The artist's place (or their best song's, type=song) in all six races at home. */
    @GetMapping("/artist/{artistId}/races")
    public ResponseEntity<List<Map<String, Object>>> places(
            @PathVariable UUID artistId,
            @RequestParam(defaultValue = "artist") String type) {
        if (!SecurityUtils.getAuthenticatedUserId().equals(artistId)) return ResponseEntity.status(403).build();
        UUID home = races.homeOf(artistId);
        if (home == null) return ResponseEntity.ok(List.of());
        return ResponseEntity.ok(races.places("song".equalsIgnoreCase(type) ? "song" : "artist",
            artistId, home, raceClock.viewerDateForRace(home)));
    }

    /** Every award the artist and their songs have won, newest first: { total, wins }. */
    @GetMapping("/artist/{artistId}/wins")
    public ResponseEntity<Map<String, Object>> wins(
            @PathVariable UUID artistId,
            @RequestParam(defaultValue = "5") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        if (!SecurityUtils.getAuthenticatedUserId().equals(artistId)) return ResponseEntity.status(403).build();
        return ResponseEntity.ok(races.wins(artistId, limit, offset));
    }
}
