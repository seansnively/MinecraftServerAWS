package com.minecraftaws.sidecar.backup;

import com.minecraftaws.common.aws.Notifier;
import com.minecraftaws.common.aws.Parameters;
import com.minecraftaws.common.rcon.Rcon;
import com.minecraftaws.common.snapshot.SnapshotKey;
import com.minecraftaws.common.snapshot.SnapshotKey.Reason;
import com.minecraftaws.common.snapshot.SnapshotStore;
import com.minecraftaws.common.snapshot.WorldArchiver;
import com.minecraftaws.common.snapshot.WorldId;
import com.minecraftaws.common.snapshot.WorldMetadata;
import com.minecraftaws.sidecar.SidecarConfig;
import com.minecraftaws.sidecar.players.NameList;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The backup sidecar's logic, driven by {@link #tick()} once a minute and {@link #shutdown()} on SIGTERM.
 *
 * <ul>
 *   <li><b>Auto snapshots</b> every {@code backupInterval} (15 min): {@code save-off → save-all flush → archive →
 *       save-on} (save-on always runs), upload, then keep the newest {@code keepAuto}. Skipped while nobody has
 *       been online since the last one, because nothing changed.
 *   <li><b>Manual snapshots</b> when {@code snapshot-request} is set by {@code mc world save}.
 *   <li><b>Player sync</b>: whitelist / ops edits in SSM are applied live over RCON.
 *   <li><b>Metrics</b>: players online, tick time, backup age (EMF).
 *   <li><b>Shutdown</b>: ECS stops this container <i>before</i> the server (it depends on it), so the final snapshot
 *       is taken while the server is still up: kick everyone, {@code save-off}, {@code save-all flush}, archive.
 *       Saving is deliberately left off, so nothing changes after the snapshot.
 * </ul>
 */
public final class BackupService {

    private static final Logger LOG = LoggerFactory.getLogger(BackupService.class);
    private static final Pattern PLAYERS = Pattern.compile("There are (\\d+)");
    private static final Pattern TICK_MS = Pattern.compile("Average time per tick: ([0-9.]+)ms");
    private static final Pattern SEED = Pattern.compile("Seed: \\[(-?\\d+)\\]");
    private static final Pattern LABEL = Pattern.compile("[A-Za-z0-9_-]{1,40}");

    /** Opens (or reuses) an RCON connection; may throw while the server is busy. */
    @FunctionalInterface
    public interface RconSupplier {
        Rcon get() throws IOException;
    }

    private final SidecarConfig config;
    private final RconSupplier rconSupplier;
    private final SnapshotStore snapshots;
    private final Parameters params;
    private final Notifier notifier;
    private final Metrics metrics;
    private final Clock clock;

    private final WorldId world;
    private final String version;
    private Rcon rcon;
    private List<String> appliedWhitelist;
    private List<String> appliedOps;
    private Instant lastAuto;
    private Instant lastSuccess;
    private boolean playedSinceSnapshot;
    private boolean takenThisSession;
    private String lastHandledRequest = Parameters.NONE;
    private int consecutiveFailures;
    private volatile boolean shuttingDown;

    public BackupService(SidecarConfig config, RconSupplier rcon, SnapshotStore snapshots, Parameters params,
                         Notifier notifier, Metrics metrics, Clock clock) throws IOException {
        this.config = config;
        this.rconSupplier = rcon;
        this.snapshots = snapshots;
        this.params = params;
        this.notifier = notifier;
        this.metrics = metrics;
        this.clock = clock;
        this.world = WorldId.parse(params.get(Parameters.ACTIVE_WORLD));
        this.version = params.get(Parameters.VERSION); // fixed for the life of this task
        this.appliedWhitelist = NameList.parse(params.find(Parameters.WHITELIST).orElse("-"));
        this.appliedOps = NameList.parse(params.find(Parameters.OPS).orElse("-"));
        this.lastAuto = clock.instant();
        this.lastSuccess = clock.instant();
        // A request left over from before this task started is stale; don't act on it.
        params.find(Parameters.SNAPSHOT_REQUEST).filter(v -> !v.equals(Parameters.NONE)).ifPresent(v -> {
            LOG.info("Clearing stale snapshot request {}", v);
            params.put(Parameters.SNAPSHOT_REQUEST, Parameters.NONE);
        });
        if (!worldIsOurs()) {
            throw new IOException("Local world does not match active world " + world + "; refusing to back up");
        }
    }

    /** One iteration of the minute loop. Never throws: a bad minute must not kill the sidecar. */
    public synchronized void tick() {
        if (shuttingDown) {
            return;
        }
        int players = -1;
        try {
            players = playersOnline();
            if (players > 0) {
                playedSinceSnapshot = true;
            }
            syncPlayers();
            handleSnapshotRequest();
            if (Duration.between(lastAuto, clock.instant()).compareTo(config.backupInterval()) >= 0) {
                autoSnapshot();
            }
        } catch (IOException | RuntimeException e) {
            LOG.warn("Backup loop iteration failed: {}", e.toString());
            dropConnection();
        } finally {
            Map<String, Number> m = new LinkedHashMap<>();
            if (players >= 0) {
                m.put("PlayersOnline", players);
            }
            tickTimeMs().ifPresent(t -> m.put("TickTimeMs", t));
            m.put("LastBackupAgeSeconds", Duration.between(lastSuccess, clock.instant()).toSeconds());
            m.put("ServerUp", players >= 0 ? 1 : 0);
            metrics.emit(m);
        }
    }

    /** Auto snapshot if anything could have changed since the last one. */
    void autoSnapshot() throws IOException {
        lastAuto = clock.instant();
        if (takenThisSession && !playedSinceSnapshot) {
            LOG.info("Nobody online since the last snapshot of {}; skipping", world);
            return;
        }
        snapshot(Reason.AUTO, Optional.empty(), true);
    }

    /** Final snapshot on SIGTERM; see class comment. Safe to call once. */
    public synchronized void shutdown() {
        if (shuttingDown) {
            return;
        }
        shuttingDown = true;
        LOG.info("Shutting down: taking the final snapshot of {}", world);
        try {
            try {
                Rcon r = rcon();
                r.command("say The server is closing now. Thanks for playing!");
                r.command("kick @a The server is closing (world saved and backed up).");
            } catch (IOException e) {
                LOG.warn("Could not reach the server to kick players: {}", e.getMessage());
            }
            snapshot(Reason.SHUTDOWN, Optional.empty(), false);
        } catch (IOException | RuntimeException e) {
            LOG.error("FINAL SNAPSHOT FAILED for {}: {}", world, e.toString());
            notifier.notify("Minecraft final backup failed",
                    "The shutdown backup of " + world + " failed (" + e.getMessage() + "). The last 15-minute backup is still "
                            + "available; up to 15 minutes of play may be lost.");
            metrics.emit(Map.of("BackupFailure", 1));
        } finally {
            dropConnection();
        }
    }

    /**
     * Takes a consistent snapshot and uploads it.
     *
     * @param resumeSaving false only for the shutdown snapshot (leave saving off so nothing changes afterwards)
     */
    SnapshotKey snapshot(Reason reason, Optional<String> label, boolean resumeSaving) throws IOException {
        if (!worldIsOurs()) {
            throw new IOException("World on disk is not " + world);
        }
        Path work = config.workDir();
        Files.createDirectories(work);
        Path archive = work.resolve(reason.prefix() + ".tar.gz");
        WorldArchiver.Result result;
        boolean rconOk = true;
        try {
            Rcon r = rcon();
            expect(r.command("save-off"), "saving", "save-off");
            try {
                String flushed = r.command("save-all flush");
                if (!flushed.contains("Saved the game")) {
                    LOG.warn("Unexpected reply to save-all flush: {}", flushed);
                }
                new ProcessBuilder("sync").inheritIO().start().waitFor();
                result = WorldArchiver.archive(config.dataDir(), SidecarConfig.WORLD_DIR, archive);
            } finally {
                if (resumeSaving) {
                    r.command("save-on");
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted during snapshot", e);
        } catch (IOException e) {
            if (reason != Reason.SHUTDOWN || Files.exists(archive)) {
                failure(reason, e);
                throw e;
            }
            // Shutdown with the server already gone: its files are final (it saved on exit or crashed). Archive anyway.
            LOG.warn("RCON unavailable during shutdown ({}); archiving the files as they are", e.getMessage());
            rconOk = false;
            result = WorldArchiver.archive(config.dataDir(), SidecarConfig.WORLD_DIR, archive);
        }
        try {
            Instant now = clock.instant();
            SnapshotKey key = snapshots.upload(world, reason, version, archive, result, now, label);
            WorldMetadata meta = snapshots.metadata(world).orElse(WorldMetadata.fresh(world, version, now));
            if (meta.seed() == null && rconOk) {
                meta = meta.withSeed(actualSeed().orElse(null)); // so `mc world list` can show it
            }
            boolean hold = Boolean.parseBoolean(params.find(Parameters.HOLD_VERSION).orElse("false"));
            snapshots.setMetadata(world, meta.saved(version, playedSinceSnapshot, hold, now));
            if (reason == Reason.AUTO) {
                snapshots.pruneAuto(world, config.keepAuto());
            }
            playedSinceSnapshot = false;
            takenThisSession = true;
            lastSuccess = now;
            consecutiveFailures = 0;
            metrics.emit(Map.of("BackupSuccess", 1, "BackupBytes", result.compressedBytes()));
            LOG.info("{} snapshot of {} done{}", reason, world, rconOk ? "" : " (server was already stopped)");
            return key;
        } catch (IOException | RuntimeException e) {
            failure(reason, e);
            throw e;
        } finally {
            Files.deleteIfExists(archive);
        }
    }

    private void failure(Reason reason, Exception e) {
        consecutiveFailures++;
        metrics.emit(Map.of("BackupFailure", 1));
        LOG.error("{} snapshot of {} failed: {}", reason, world, e.toString());
        if (consecutiveFailures == 2) {
            notifier.notify("Minecraft backups are failing",
                    "The last two backups of " + world + " failed. Latest error: " + e.getMessage());
        }
    }

    private void handleSnapshotRequest() throws IOException {
        String req = params.find(Parameters.SNAPSHOT_REQUEST).orElse(Parameters.NONE);
        if (req.equals(Parameters.NONE) || req.equals(lastHandledRequest)) {
            return;
        }
        lastHandledRequest = req;
        int bar = req.indexOf('|');
        String rawLabel = bar >= 0 ? req.substring(bar + 1) : "manual";
        Optional<String> label = Optional.of(LABEL.matcher(rawLabel).matches() ? rawLabel : "manual");
        LOG.info("Manual snapshot requested ({})", req);
        SnapshotKey key = snapshot(Reason.MANUAL, label, true);
        params.put(Parameters.SNAPSHOT_REQUEST, Parameters.NONE);
        rcon().command("say World saved (" + label.get() + ")");
        LOG.info("Manual snapshot {} done", key.toKey());
    }

    /** Applies whitelist/ops changes made with `mc players ...` while the server runs. */
    void syncPlayers() throws IOException {
        List<String> wl = NameList.parse(params.find(Parameters.WHITELIST).orElse("-"));
        List<String> ops = NameList.parse(params.find(Parameters.OPS).orElse("-"));
        Rcon r = null;
        List<String> addWl = NameList.minus(wl, appliedWhitelist);
        List<String> removeWl = NameList.minus(appliedWhitelist, wl);
        List<String> addOps = NameList.minus(ops, appliedOps);
        List<String> removeOps = NameList.minus(appliedOps, ops);
        if (addWl.isEmpty() && removeWl.isEmpty() && addOps.isEmpty() && removeOps.isEmpty()) {
            return;
        }
        r = rcon();
        for (String n : addWl) {
            LOG.info("whitelist add {}: {}", n, r.command("whitelist add " + n));
        }
        for (String n : removeWl) {
            LOG.info("whitelist remove {}: {}", n, r.command("whitelist remove " + n));
        }
        for (String n : removeOps) {
            r.command("deop " + n);
        }
        for (String n : addOps) {
            r.command("op " + n);
        }
        if (!removeWl.isEmpty()) {
            r.command("whitelist reload"); // with enforce-whitelist, kicks anyone no longer allowed
        }
        appliedWhitelist = wl;
        appliedOps = ops;
    }

    private int playersOnline() throws IOException {
        Matcher m = PLAYERS.matcher(rcon().command("list"));
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    private Optional<Double> tickTimeMs() {
        try {
            Matcher m = TICK_MS.matcher(rcon().command("tick query"));
            return m.find() ? Optional.of(Double.parseDouble(m.group(1))) : Optional.empty();
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    private Optional<String> actualSeed() {
        try {
            Matcher m = SEED.matcher(rcon().command("seed"));
            return m.find() ? Optional.of(m.group(1)) : Optional.empty();
        } catch (IOException | RuntimeException e) {
            dropConnection();
            return Optional.empty();
        }
    }

    private boolean worldIsOurs() throws IOException {
        Path marker = config.worldMarker();
        return Files.exists(marker) && Files.readString(marker, StandardCharsets.UTF_8).trim().equals(world.toString());
    }

    private Rcon rcon() throws IOException {
        if (rcon == null) {
            rcon = rconSupplier.get();
        }
        return rcon;
    }

    private void dropConnection() {
        if (rcon != null) {
            rcon.close();
            rcon = null;
        }
    }

    private static void expect(String reply, String fragment, String command) {
        if (!reply.toLowerCase(java.util.Locale.ROOT).contains(fragment)) {
            LOG.warn("Unexpected reply to {}: {}", command, reply);
        }
    }

    /** Visible for tests. */
    WorldId world() {
        return world;
    }
}
