package com.minecraftaws.common.snapshot;

import java.util.regex.Pattern;

/** Validation for Minecraft version ids as they appear in Mojang's manifest (e.g. {@code 26.3}, {@code 26.4-snapshot-10}). */
public final class MinecraftVersions {

    /** Conservative charset that is safe in S3 keys and file names. No capturing groups. */
    public static final Pattern PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9.+-]{0,39}");

    private MinecraftVersions() {}

    /**
     * Orders release-style ids: numeric parts compare numerically ({@code 1.21.4 < 26.1 < 26.3 < 26.10});
     * a suffix ({@code -pre1}, {@code -rc1}, {@code -snapshot-3}) sorts before the plain release with the same
     * numbers. Good enough for the downgrade guard, which only ever compares releases the server ran.
     */
    public static int compare(String a, String b) {
        String[] pa = a.split("-", 2);
        String[] pb = b.split("-", 2);
        String[] na = pa[0].split("\\.");
        String[] nb = pb[0].split("\\.");
        for (int i = 0; i < Math.max(na.length, nb.length); i++) {
            int x = i < na.length ? parse(na[i]) : 0;
            int y = i < nb.length ? parse(nb[i]) : 0;
            if (x != y) {
                return Integer.compare(x, y);
            }
        }
        boolean sa = pa.length > 1;
        boolean sb = pb.length > 1;
        if (sa != sb) {
            return sa ? -1 : 1;
        }
        return sa ? pa[1].compareTo(pb[1]) : 0;
    }

    private static int parse(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public static String requireValid(String version) {
        if (version == null || !PATTERN.matcher(version).matches() || version.contains("..")) {
            throw new IllegalArgumentException("Unsupported Minecraft version string: " + version);
        }
        return version;
    }
}
