package com.minecraftaws.common.snapshot;

import java.util.regex.Pattern;

/** Validation for Minecraft version ids as they appear in Mojang's manifest (e.g. {@code 26.3}, {@code 26.4-snapshot-10}). */
public final class MinecraftVersions {

    /** Conservative charset that is safe in S3 keys and file names. No capturing groups. */
    public static final Pattern PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9.+-]{0,39}");

    private MinecraftVersions() {}

    public static String requireValid(String version) {
        if (version == null || !PATTERN.matcher(version).matches() || version.contains("..")) {
            throw new IllegalArgumentException("Unsupported Minecraft version string: " + version);
        }
        return version;
    }
}
