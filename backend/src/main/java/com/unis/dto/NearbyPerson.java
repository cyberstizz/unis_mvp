package com.unis.dto;

import java.util.UUID;

/**
 * One circle in the Messages strip: someone from the viewer's own area they
 * haven't talked to yet. Only what the circle shows; nothing private.
 *
 *   name   the artist name if set, otherwise the username
 *   role   "artist" | "listener" (which profile page the circle opens)
 */
public record NearbyPerson(UUID userId, String name, String photoUrl, String role) {}
