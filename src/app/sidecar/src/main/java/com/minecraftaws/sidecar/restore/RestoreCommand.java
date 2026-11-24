package com.minecraftaws.sidecar.restore;

import com.minecraftaws.common.aws.Notifier;
import com.minecraftaws.common.aws.Parameters;
import com.minecraftaws.common.aws.ServiceControl;
import com.minecraftaws.common.snapshot.LatestPointer;
import com.minecraftaws.common.snapshot.MinecraftVersions;
import com.minecraftaws.common.snapshot.SnapshotKey;
import com.minecraftaws.common.snapshot.SnapshotStore;
import com.minecraftaws.common.snapshot.WorldArchiver;
import com.minecraftaws.common.snapshot.WorldId;
import com.minecraftaws.common.snapshot.WorldMetadata;
import com.minecraftaws.sidecar.SidecarConfig;
import com.minecraftaws.sidecar.players.NameList;
import com.minecraftaws.sidecar.players.PlayerFiles;
import com.minecraftaws.sidecar.players.UuidResolver;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Init container: prepares /data so the Minecraft container can start (it only starts if this exits 0).
 *
 * <ol>
 *   <li>Pick the active world and the snapshot to restore ({@code restore-key}, else LATEST.json, else newest).
 *   <li><b>Downgrade guard</b>: refuse if the world was last saved on a newer Minecraft than the pinned version.
 *   <li>Download, verify the checksum, extract to a staging dir, check {@code level.dat}, swap into place.
 *       If the newest snapshot is broken, fall back to older ones.
 *   <li>Render whitelist.json / ops.json with UUIDs; create WORLD.json for a brand-new world.
 * </ol>
 *
 * On a refusal or when no snapshot can be restored, the service is turned off (so ECS doesn't retry in a loop)
 * and the operator is emailed. A world with no snapshots at all is simply generated fresh by Minecraft.
 */
public final class RestoreCommand {

    private static final Logger LOG = LoggerFactory.getLogger(RestoreCommand.class);

    public static final int OK = 0;
    public static final int REFUSED_DOWNGRADE = 3;
    public static final int RESTORE_FAILED = 4;
    public static final int BAD_CONFIG = 5;
    /** How many snapshots to try before giving up when the newest ones are corrupt. */
    static final int MAX_ATTEMPTS = 3;

    private final SidecarConfig config;
    private final SnapshotStore snapshots;
    private final Parameters params;
    private final UuidResolver uuids;
    private final ServiceControl service;
    private final Notifier notifier;
    private final Clock clock;

    public RestoreCommand(SidecarConfig config, SnapshotStore snapshots, Parameters params, UuidResolver uuids,
                          ServiceControl service, Notifier notifier, Clock clock) {
        this.config = config;
        this.snapshots = snapshots;
        this.params = params;
        this.uuids = uuids;
        this.service = service;
        this.notifier = notifier;
        this.clock = clock;
    }

    public int run() throws IOException {
        WorldId world;
        String version;
        try {
            world = WorldId.parse(params.get(Parameters.ACTIVE_WORLD));
            version = MinecraftVersions.requireValid(params.get(Parameters.VERSION));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return abort(BAD_CONFIG, "Minecraft server settings are invalid", e.getMessage());
        }
        String restoreKey = params.find(Parameters.RESTORE_KEY).orElse(Parameters.LATEST);
        Files.createDirectories(config.dataDir());
        LOG.info("Preparing world {} for Minecraft {} (restore-key={})", world, version, restoreKey);

        Optional<WorldMetadata> meta = snapshots.metadata(world);
        NewWorldOptions options;
        try {
            options = NewWorldOptions.parse(params.find(Parameters.NEW_WORLD), world);
        } catch (IllegalArgumentException e) {
            return abort(BAD_CONFIG, "Minecraft server settings are invalid", e.getMessage());
        }
        boolean specific = !Parameters.LATEST.equals(restoreKey);
        // An explicitly chosen backup is judged by its own version below, so an upgrade can be undone.
        if (!specific && meta.isPresent() && MinecraftVersions.compare(meta.get().lastVersion(), version) > 0) {
            return refuseDowngrade(world, meta.get().lastVersion(), version);
        }

        if (!specific && localWorldIs(world)) {
            LOG.info("World {} is already on local disk (same instance restart); keeping it", world);
        } else {
            List<SnapshotKey> candidates = candidates(world, restoreKey);
            if (candidates.isEmpty()) {
                if (specific) {
                    return abort(RESTORE_FAILED, "Minecraft restore failed",
                            "The requested backup " + restoreKey + " was not found. Run: mc restore latest");
                }
                LOG.info("World {} has no snapshots yet: Minecraft will generate it", world);
                WorldArchiver.deleteTree(config.worldDir());
            } else {
                SnapshotKey restored = null;
                for (SnapshotKey k : candidates.subList(0, Math.min(MAX_ATTEMPTS, candidates.size()))) {
                    if (MinecraftVersions.compare(k.minecraftVersion(), version) > 0) {
                        return refuseDowngrade(world, k.minecraftVersion(), version);
                    }
                    try {
                        restoreSnapshot(k);
                        restored = k;
                        break;
                    } catch (IOException e) {
                        LOG.error("Snapshot {} could not be restored: {}", k.toKey(), e.getMessage());
                        if (specific) {
                            break;
                        }
                    }
                }
                if (restored == null) {
                    return abort(RESTORE_FAILED, "Minecraft restore failed",
                            "None of the newest backups of " + world + " could be restored, so the server was turned off "
                                    + "to protect the world. Check the restore logs (mc logs restore).");
                }
                if (!restored.equals(candidates.get(0))) {
                    notifier.notify("Minecraft restored an older backup",
                            "The newest backup of " + world + " was damaged, so " + restored.toKey() + " was restored instead.");
                }
                LOG.info("Restored {}", restored.toKey());
            }
            Files.writeString(config.worldMarker(), world.toString(), StandardCharsets.UTF_8);
        }

        WorldMetadata current = meta.orElseGet(() ->
                WorldMetadata.fresh(world, version, clock.instant(), options.gameMode(), options.seed()));
        if (specific) {
            current = current.rolledBackTo(version);
        }
        if (meta.isEmpty() || specific) {
            snapshots.setMetadata(world, current);
        }
        writeServerProperties(current);
        writePlayerFiles();
        if (specific) {
            params.put(Parameters.RESTORE_KEY, Parameters.LATEST);
        }
        return OK;
    }

    private boolean localWorldIs(WorldId world) throws IOException {
        Path marker = config.worldMarker();
        return Files.exists(config.worldDir().resolve("level.dat"))
                && Files.exists(marker)
                && Files.readString(marker, StandardCharsets.UTF_8).trim().equals(world.toString());
    }

    /** Snapshots to try, best first. */
    private List<SnapshotKey> candidates(WorldId world, String restoreKey) throws IOException {
        if (!Parameters.LATEST.equals(restoreKey)) {
            Optional<SnapshotKey> k = SnapshotKey.parse(restoreKey);
            if (k.isEmpty() || !k.get().world().equals(world) || !k.get().serverName().equals(snapshots.serverName())) {
                LOG.error("restore-key {} is not a snapshot of {}", restoreKey, world);
                return List.of();
            }
            return snapshots.allNewestFirst(world).contains(k.get()) ? List.of(k.get()) : List.of();
        }
        List<SnapshotKey> all = new ArrayList<>(snapshots.allNewestFirst(world));
        Optional<SnapshotKey> latest = snapshots.latest(world).map(LatestPointer::key).flatMap(SnapshotKey::parse);
        latest.ifPresent(l -> {
            all.remove(l);
            all.addFirst(l);
        });
        return all;
    }

    private void restoreSnapshot(SnapshotKey key) throws IOException {
        Path work = config.workDir();
        WorldArchiver.deleteTree(work);
        Files.createDirectories(work);
        Path archive = work.resolve("restore.tar.gz");
        Path staging = work.resolve("staging");
        try {
            snapshots.download(key, archive);
            WorldArchiver.extract(archive, staging);
            Path newWorld = staging.resolve(SidecarConfig.WORLD_DIR);
            if (!Files.isRegularFile(newWorld.resolve("level.dat"))) {
                throw new IOException("Snapshot " + key.toKey() + " has no world/level.dat");
            }
            WorldArchiver.deleteTree(config.worldDir());
            Files.move(newWorld, config.worldDir(), StandardCopyOption.ATOMIC_MOVE);
        } finally {
            WorldArchiver.deleteTree(work);
        }
    }

    /**
     * Per-world settings. The itzg image keeps these two (MODE/SEED are not set in its environment) and adds
     * everything else from its environment (verified by RealServerIT).
     */
    private void writeServerProperties(WorldMetadata meta) throws IOException {
        Files.writeString(config.dataDir().resolve("server.properties"),
                "gamemode=" + meta.gameMode() + "\nlevel-seed=" + (meta.seed() == null ? "" : meta.seed()) + "\n",
                StandardCharsets.UTF_8);
    }

    private void writePlayerFiles() throws IOException {
        List<String> allowed = NameList.parse(params.find(Parameters.WHITELIST).orElse("-"));
        List<String> ops = NameList.parse(params.find(Parameters.OPS).orElse("-"));
        // Ops must also be allowed to join (an op who isn't whitelisted is still blocked by enforce-whitelist).
        List<String> opsAllowed = ops.stream().filter(o -> NameList.minus(List.of(o), allowed).isEmpty()).toList();
        PlayerFiles.write(config.dataDir(), uuids.resolve(allowed), uuids.resolve(opsAllowed));
        LOG.info("Whitelist: {} player(s); ops: {}", allowed.size(), opsAllowed.size());
    }

    private int refuseDowngrade(WorldId world, String saved, String pinned) {
        return abort(REFUSED_DOWNGRADE, "Minecraft did not start: version too old for " + world,
                "World " + world + " was last saved on Minecraft " + saved + ", but the server is set to " + pinned
                        + ". Opening a world on an older version can corrupt it, so the server was turned off.\n\n"
                        + "To fix: mc world load " + world + "   (sets the right version), then mc start.");
    }

    private int abort(int code, String subject, String message) {
        LOG.error("{}: {}", subject, message);
        notifier.notify(subject, message);
        try {
            service.stopService();
        } catch (RuntimeException e) {
            LOG.error("Could not turn the service off: {}", e.toString());
        }
        return code;
    }
}
