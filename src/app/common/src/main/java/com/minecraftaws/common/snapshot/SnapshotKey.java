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
 * {@code worlds/<server>/<world-id>/<reason>/<yyyy-MM-dd'T'HH-mm-ss'Z'>_<mcVersion>.tar.gz}.
 *
 * <p>A server holds several worlds (see {@link WorldId}); each has its own snapshots and retention.
 *
 * <p>Timestamps are UTC with dashes instead of colons, so keys sort lexicographically
 * in chronological order and need no URL escaping.
 */
public record SnapshotKey(String serverName, WorldId world, Reason reason, Instant takenAt, String minecraftVersion)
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
    private static final Pattern KEY = Pattern.compile(
            "^" + ROOT + "/([a-z0-9-]+)/(" + WorldId.PATTERN.pattern() + ")/(auto|shutdown|pre-update|manual)/"
                    + "(\\d{4}-\\d{2}-\\d{2}T\\d{2}-\\d{2}-\\d{2}Z)_(" + MinecraftVersions.PATTERN.pattern() + ")"
                    + Pattern.quote(SUFFIX) + "$");

    public SnapshotKey {
        Objects.requireNonNull(serverName, "serverName");
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(takenAt, "takenAt");
        Objects.requireNonNull(minecraftVersion, "minecraftVersion");
        MinecraftVersions.requireValid(minecraftVersion);
        takenAt = takenAt.with(java.time.temporal.ChronoField.NANO_OF_SECOND, 0);
    }

    /** The S3 prefix that holds everything for one world, ending in '/'. */
    public static String worldPrefix(String serverName, WorldId world) {
        return ROOT + "/" + serverName + "/" + world + "/";
    }

    /** The S3 prefix that holds one world's snapshots of one reason, ending in '/'. */
    public static String prefix(String serverName, WorldId world, Reason reason) {
        return worldPrefix(serverName, world) + reason.prefix() + "/";
    }

    public String toKey() {
        return prefix(serverName, world, reason) + TIMESTAMP.format(takenAt) + "_" + minecraftVersion + SUFFIX;
    }

    /** Value of the {@code snapshot-reason} object tag that S3 lifecycle rules match on. */
    public String reasonTag() {
        return reason.prefix();
    }

    /** Parses a key produced by {@link #toKey()}; empty for anything else in the bucket. */
    public static Optional<SnapshotKey> parse(String key) {
        Matcher m = KEY.matcher(key);
        if (!m.matches()) {
            return Optional.empty();
        }
        Instant takenAt = Instant.from(TIMESTAMP.parse(m.group(4)));
        return Optional.of(new SnapshotKey(
                m.group(1), WorldId.parse(m.group(2)), Reason.fromPrefix(m.group(3)), takenAt, m.group(5)));
    }

    /** Oldest first. */
    @Override
    public int compareTo(SnapshotKey other) {
        return takenAt.compareTo(other.takenAt);
    }
}
