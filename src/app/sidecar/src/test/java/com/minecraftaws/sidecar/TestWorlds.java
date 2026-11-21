package com.minecraftaws.sidecar;

import com.minecraftaws.common.snapshot.SnapshotKey;
import com.minecraftaws.common.snapshot.SnapshotKey.Reason;
import com.minecraftaws.common.snapshot.SnapshotStore;
import com.minecraftaws.common.snapshot.WorldArchiver;
import com.minecraftaws.common.snapshot.WorldId;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/** Shared helpers: config pointing at a temp /data, and worlds/snapshots with recognizable content. */
public final class TestWorlds {

    private TestWorlds() {}

    public static SidecarConfig config(Path dataDir) {
        return SidecarConfig.fromEnvironment(Map.of(
                "SERVER_NAME", "friends", "BUCKET", "b", "PARAM_PREFIX", "/minecraft/friends",
                "DATA_DIR", dataDir.toString(), "RCON_PASSWORD", "pw", "KEEP_AUTO", "4", "BACKUP_INTERVAL_MINUTES", "15",
                "CLUSTER_NAME", "c", "SERVICE_NAME", "s"));
    }

    /** Writes /data/world with level.dat containing {@code marker}. */
    public static void writeWorld(Path dataDir, String marker) throws IOException {
        Path w = dataDir.resolve("world");
        Files.createDirectories(w.resolve("region"));
        Files.writeString(w.resolve("level.dat"), marker);
        Files.writeString(w.resolve("region/r.0.0.mca"), "region-" + marker);
    }

    /** Uploads a snapshot whose level.dat contains {@code marker}. */
    public static SnapshotKey snapshot(SnapshotStore store, Path scratch, WorldId world, Reason reason, String version,
                                       Instant at, String marker) throws IOException {
        Path data = Files.createTempDirectory(scratch, "snap");
        writeWorld(data, marker);
        Path archive = scratch.resolve("snap-" + at.toEpochMilli() + ".tar.gz");
        WorldArchiver.Result r = WorldArchiver.archive(data, "world", archive);
        return store.upload(world, reason, version, archive, r, at, Optional.empty());
    }

    public static Instant t(int minutes) {
        return Instant.parse("2026-11-27T19:00:00Z").plus(Duration.ofMinutes(minutes));
    }
}
