package com.minecraftaws.common.snapshot;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * S3 object key for a world snapshot:
 * {@code worlds/<server>/<reason>/<yyyy-MM-dd'T'HH-mm-ss'Z'>_<mcVersion>.tar.gz}.
 *
 * <p>Timestamps are UTC with dashes instead of colons, so keys sort lexicographically
 * in chronological order and need no URL escaping.
 */
public record SnapshotKey(String serverName, Reason reason, Instant takenAt, String minecraftVersion)
        implements Comparable<SnapshotKey> {

    /** Why the snapshot was taken; also its S3 sub-prefix and retention class. */
    public enum Reason {
        /** Every 15 minutes while running; newest N kept by code. */
        AUTO,
        /** Final snapshot when the task stops; expired by lifecycle (60 days). */
        SHUTDOWN,
        /** Copy of LATEST before a version upgrade; expired by lifecycle (60 days). */
        PRE_UPDATE,
        /** Operator-requested; kept forever. */
        MANUAL;

        public String prefix() {
            return name().toLowerCase(Locale.ROOT).replace('_', '-');
        }

        public static Reason fromPrefix(String prefix) {
            return valueOf(prefix.toUpperCase(Locale.ROOT).replace('-', '_'));
        }
    }

    public static final String ROOT = "worlds";
    public static final String SUFFIX = ".tar.gz";

    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH-mm-ss'Z'").withZone(ZoneOffset.UTC);
    private static final Pattern VERSION = Pattern.compile("[A-Za-z0-9.+-]{1,40}");
    private static final Pattern KEY = Pattern.compile(
            "^" + ROOT + "/([a-z0-9-]+)/(auto|shutdown|pre-update|manual)/"
                    + "(\\d{4}-\\d{2}-\\d{2}T\\d{2}-\\d{2}-\\d{2}Z)_(" + VERSION.pattern() + ")"
                    + Pattern.quote(SUFFIX) + "$");

    public SnapshotKey {
        Objects.requireNonNull(serverName, "serverName");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(takenAt, "takenAt");
        Objects.requireNonNull(minecraftVersion, "minecraftVersion");
        if (!VERSION.matcher(minecraftVersion).matches()) {
            throw new IllegalArgumentException("Unsupported Minecraft version string: " + minecraftVersion);
        }
        takenAt = takenAt.with(java.time.temporal.ChronoField.NANO_OF_SECOND, 0);
    }

    /** The S3 prefix that holds all snapshots of one reason, ending in '/'. */
    public static String prefix(String serverName, Reason reason) {
        return ROOT + "/" + serverName + "/" + reason.prefix() + "/";
    }

    public String toKey() {
        return prefix(serverName, reason) + TIMESTAMP.format(takenAt) + "_" + minecraftVersion + SUFFIX;
    }

    /** Parses a key produced by {@link #toKey()}; empty for anything else in the bucket. */
    public static Optional<SnapshotKey> parse(String key) {
        Matcher m = KEY.matcher(key);
        if (!m.matches()) {
            return Optional.empty();
        }
        Instant takenAt = Instant.from(TIMESTAMP.parse(m.group(3)));
        return Optional.of(new SnapshotKey(m.group(1), Reason.fromPrefix(m.group(2)), takenAt, m.group(4)));
    }

    /** Oldest first. */
    @Override
    public int compareTo(SnapshotKey other) {
        return takenAt.compareTo(other.takenAt);
    }
}
