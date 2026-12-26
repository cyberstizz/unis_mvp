package com.unis.util;

import java.util.Set;

/**
 * Harlem's eight ZIP codes and which side of 125th St each is on. East Harlem
 * (10029, 10035) counts as Harlem until it has its own area; the saved ZIP is
 * what would move its members then. The web sign-up uses the same list
 * (unis-sample src/utils/harlemZips.js): change both together.
 */
public final class HarlemZips {

    private static final Set<String> UPTOWN = Set.of("10030", "10031", "10037", "10039");
    private static final Set<String> DOWNTOWN = Set.of("10026", "10029");
    /** 125th St runs through these, so the person says which side they're on. */
    private static final Set<String> BOTH = Set.of("10027", "10035");

    private HarlemZips() {}

    /** "10027" from "10027" or "10027-1234"; null when it isn't a US ZIP. */
    public static String clean(String raw) {
        if (raw == null) return null;
        String zip = raw.trim();
        return zip.matches("\\d{5}(-\\d{4})?") ? zip.substring(0, 5) : null;
    }

    /** Could someone with this ZIP live in this area? Only Harlem's two halves are checked. */
    public static boolean fits(String zip, String areaName) {
        if ("Uptown Harlem".equalsIgnoreCase(areaName)) return UPTOWN.contains(zip) || BOTH.contains(zip);
        if ("Downtown Harlem".equalsIgnoreCase(areaName)) return DOWNTOWN.contains(zip) || BOTH.contains(zip);
        return true;
    }
}
