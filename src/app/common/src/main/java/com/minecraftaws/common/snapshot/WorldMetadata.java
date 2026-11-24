package com.minecraftaws.common.snapshot;

import java.time.Instant;

/**
 * {@code worlds/<server>/<world-id>/WORLD.json}. Read by {@code mc world list} (bash greps the flat fields).
 *
 * @param name           world name without the version suffix
 * @param createdVersion version the world was generated on (also part of its id)
 * @param lastVersion    newest version the world has been saved with; restores refuse older versions
 * @param createdAt      first start
 * @param lastPlayedAt   last snapshot that saw players online (null if never played)
 * @param holdVersion    whether automatic updates were paused for this world at its last snapshot
 * @param gameMode       {@code survival} or {@code creative}, chosen at creation (null in old files = survival)
 * @param seed           world seed; null until chosen at creation or read from the running server
 */
public record WorldMetadata(
        String name, String createdVersion, String lastVersion, Instant createdAt, Instant lastPlayedAt, boolean holdVersion,
        String gameMode, String seed) {

    public static final String DEFAULT_GAME_MODE = "survival";

    public WorldMetadata {
        gameMode = gameMode == null ? DEFAULT_GAME_MODE : gameMode;
    }

    public static WorldMetadata fresh(WorldId id, String version, Instant now) {
        return fresh(id, version, now, DEFAULT_GAME_MODE, null);
    }

    public static WorldMetadata fresh(WorldId id, String version, Instant now, String gameMode, String seed) {
        return new WorldMetadata(id.name(), id.createdVersion(), version, now, null, false, gameMode, seed);
    }

    public WorldMetadata saved(String version, boolean playedSinceLast, boolean hold, Instant now) {
        String last = MinecraftVersions.compare(version, lastVersion) > 0 ? version : lastVersion;
        return new WorldMetadata(name, createdVersion, last, createdAt, playedSinceLast ? now : lastPlayedAt, hold, gameMode, seed);
    }

    /** After the operator deliberately rolled back to a backup: the world is on that (older) version again. */
    public WorldMetadata rolledBackTo(String version) {
        return new WorldMetadata(name, createdVersion, version, createdAt, lastPlayedAt, holdVersion, gameMode, seed);
    }

    public WorldMetadata withSeed(String value) {
        return new WorldMetadata(name, createdVersion, lastVersion, createdAt, lastPlayedAt, holdVersion, gameMode, value);
    }
}
