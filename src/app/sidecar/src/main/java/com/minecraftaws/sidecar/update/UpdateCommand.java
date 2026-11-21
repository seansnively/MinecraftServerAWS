package com.minecraftaws.sidecar.update;

import com.minecraftaws.common.aws.Notifier;
import com.minecraftaws.common.aws.Parameters;
import com.minecraftaws.common.mojang.MojangApi;
import com.minecraftaws.common.snapshot.LatestPointer;
import com.minecraftaws.common.snapshot.MinecraftVersions;
import com.minecraftaws.common.snapshot.SnapshotKey;
import com.minecraftaws.common.snapshot.SnapshotKey.Reason;
import com.minecraftaws.common.snapshot.SnapshotStore;
import com.minecraftaws.common.snapshot.WorldId;
import java.io.IOException;
import java.time.Clock;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Pre-open update check (Fargate task, ~20 minutes before each scheduled session, or {@code mc start --update}).
 *
 * <p>Only the <b>active</b> world is touched, and only when updates aren't held. The server is off at this
 * point, so the world's LATEST snapshot is exactly what the new version will upgrade: it is copied to
 * {@code pre-update/} (server-side copy, consistent by construction) <i>before</i> the version is bumped.
 * If anything fails, the version is left alone and the server opens on the old version, the safe outcome.
 */
public final class UpdateCommand {

    private static final Logger LOG = LoggerFactory.getLogger(UpdateCommand.class);

    public enum Outcome { UP_TO_DATE, UPDATED, HELD, PINNED, NOTIFIED, NEEDS_NEWER_JAVA, FAILED }

    private final SnapshotStore snapshots;
    private final Parameters params;
    private final MojangApi mojang;
    private final Notifier notifier;
    private final Clock clock;
    private final String policy;
    private final int imageJava;

    public UpdateCommand(SnapshotStore snapshots, Parameters params, MojangApi mojang, Notifier notifier, Clock clock,
                         String policy, int imageJava) {
        this.snapshots = snapshots;
        this.params = params;
        this.mojang = mojang;
        this.notifier = notifier;
        this.clock = clock;
        this.policy = policy;
        this.imageJava = imageJava;
    }

    public Outcome run() {
        try {
            return check();
        } catch (IOException | RuntimeException e) {
            LOG.error("Update check failed; keeping the current version: {}", e.toString());
            return Outcome.FAILED;
        }
    }

    private Outcome check() throws IOException {
        if ("pinned".equals(policy)) {
            LOG.info("Version policy is pinned; not checking for updates");
            return Outcome.PINNED;
        }
        WorldId world = WorldId.parse(params.get(Parameters.ACTIVE_WORLD));
        String current = params.get(Parameters.VERSION);
        if (Boolean.parseBoolean(params.find(Parameters.HOLD_VERSION).orElse("false"))) {
            LOG.info("Updates are paused for {} (hold-version=true); staying on {}", world, current);
            return Outcome.HELD;
        }
        MojangApi.Release latest = mojang.latestRelease();
        if (MinecraftVersions.compare(latest.id(), current) <= 0) {
            LOG.info("{} is up to date on Minecraft {}", world, current);
            return Outcome.UP_TO_DATE;
        }
        int java = mojang.requiredJavaMajor(latest);
        if (java > imageJava) {
            notifier.notify("Minecraft " + latest.id() + " needs a newer server image",
                    "Minecraft " + latest.id() + " is out but needs Java " + java + "; the server image has Java " + imageJava
                            + ". The server stays on " + current + " until the image tag in the CDK app is updated and deployed.");
            return Outcome.NEEDS_NEWER_JAVA;
        }
        if ("notify".equals(policy)) {
            notifier.notify("Minecraft " + latest.id() + " is available",
                    "World " + world + " is on " + current + ". To update: mc start --update (or set versionPolicy to auto).");
            return Outcome.NOTIFIED;
        }

        Optional<LatestPointer> pointer = snapshots.latest(world);
        String rollback = "(no backup needed: the world has not been played yet)";
        if (pointer.isPresent()) {
            SnapshotKey source = SnapshotKey.parse(pointer.get().key())
                    .orElseThrow(() -> new IOException("LATEST.json of " + world + " points at an unknown key"));
            SnapshotKey copy = snapshots.copy(source, Reason.PRE_UPDATE, clock.instant(), Optional.of("before-" + latest.id()));
            rollback = copy.toKey();
            LOG.info("Pre-update backup {}", rollback);
        }
        params.put(Parameters.VERSION, latest.id());
        LOG.info("Updated {} from Minecraft {} to {}", world, current, latest.id());
        notifier.notify("Minecraft updated to " + latest.id(),
                "World " + world + " will open on Minecraft " + latest.id() + " (was " + current + ").\n\n"
                        + "A backup from before the update is kept for 60 days: " + rollback + "\n"
                        + "Upgrades can't be undone in place. To go back: mc world load " + world
                        + " and mc restore <that backup>, or start a new world.");
        return Outcome.UPDATED;
    }
}
