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
 */
public record WorldMetadata(
        String name, String createdVersion, String lastVersion, Instant createdAt, Instant lastPlayedAt, boolean holdVersion) {

    public static WorldMetadata fresh(WorldId id, String version, Instant now) {
        return new WorldMetadata(id.name(), id.createdVersion(), version, now, null, false);
    }

    public WorldMetadata saved(String version, boolean playedSinceLast, boolean hold, Instant now) {
        String last = MinecraftVersions.compare(version, lastVersion) > 0 ? version : lastVersion;
        return new WorldMetadata(name, createdVersion, last, createdAt, playedSinceLast ? now : lastPlayedAt, hold);
    }
}
