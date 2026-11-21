package com.minecraftaws.common.snapshot;

import com.minecraftaws.common.aws.ObjectStore;
import com.minecraftaws.common.json.Json;
import com.minecraftaws.common.snapshot.SnapshotKey.Reason;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** World snapshots of one server in S3 (layout: see {@link SnapshotKey} and the CDK Storage construct). */
public final class SnapshotStore {

    private static final Logger LOG = LoggerFactory.getLogger(SnapshotStore.class);

    public static final String META_SHA256 = "sha256";
    public static final String META_VERSION = "mc-version";
    public static final String META_WORLD = "world";
    public static final String META_UNCOMPRESSED = "uncompressed-bytes";
    public static final String REASON_TAG = "snapshot-reason";
    public static final String LABEL_TAG = "label";

    /** A new auto snapshot smaller than this fraction of the previous one blocks pruning (corruption guard). */
    static final double SHRINK_GUARD = 0.5;

    /** One snapshot plus its listing info. */
    public record Snapshot(SnapshotKey key, long size) {}

    private final ObjectStore store;
    private final String serverName;

    public SnapshotStore(ObjectStore store, String serverName) {
        this.store = store;
        this.serverName = serverName;
    }

    public String serverName() {
        return serverName;
    }

    /** Uploads an archive and, on success, points LATEST.json at it. */
    public SnapshotKey upload(WorldId world, Reason reason, String minecraftVersion, Path archive, WorldArchiver.Result result,
                              Instant now, Optional<String> label) throws IOException {
        SnapshotKey key = new SnapshotKey(serverName, world, reason, now, minecraftVersion);
        Map<String, String> tags = label.map(l -> Map.of(REASON_TAG, key.reasonTag(), LABEL_TAG, l))
                .orElse(Map.of(REASON_TAG, key.reasonTag()));
        store.putFile(key.toKey(), archive, Map.of(
                META_SHA256, result.sha256(),
                META_VERSION, minecraftVersion,
                META_WORLD, world.toString(),
                META_UNCOMPRESSED, Long.toString(result.uncompressedBytes())), tags);
        // Verify what landed before trusting it as LATEST.
        String stored = store.metadata(key.toKey()).get(META_SHA256);
        if (!result.sha256().equals(stored)) {
            throw new IOException("Uploaded snapshot " + key.toKey() + " failed verification");
        }
        setLatest(world, new LatestPointer(key.toKey(), result.sha256(), minecraftVersion, key.takenAt()));
        LOG.info("Uploaded {} ({} bytes, {} files)", key.toKey(), result.compressedBytes(), result.files());
        return key;
    }

    /** Snapshots of one world and reason, oldest first. */
    public List<Snapshot> list(WorldId world, Reason reason) throws IOException {
        List<Snapshot> out = new ArrayList<>();
        for (ObjectStore.Summary s : store.list(SnapshotKey.prefix(serverName, world, reason))) {
            SnapshotKey.parse(s.key()).ifPresent(k -> out.add(new Snapshot(k, s.size())));
        }
        out.sort(Comparator.comparing(Snapshot::key));
        return out;
    }

    /** Every restorable snapshot of a world (all reasons), newest first: the restore fallback order. */
    public List<SnapshotKey> allNewestFirst(WorldId world) throws IOException {
        List<SnapshotKey> out = new ArrayList<>();
        for (ObjectStore.Summary s : store.list(SnapshotKey.worldPrefix(serverName, world))) {
            SnapshotKey.parse(s.key()).ifPresent(out::add);
        }
        out.sort(Comparator.<SnapshotKey>naturalOrder().reversed());
        return out;
    }

    /**
     * Keeps the newest {@code keep} auto snapshots and deletes the rest. Never deletes the object LATEST.json
     * points to, and does nothing if the newest snapshot is suspiciously small compared to the previous one.
     *
     * @return deleted keys
     */
    public List<String> pruneAuto(WorldId world, int keep) throws IOException {
        List<Snapshot> auto = list(world, Reason.AUTO);
        if (auto.size() <= keep) {
            return List.of();
        }
        Snapshot newest = auto.get(auto.size() - 1);
        Snapshot previous = auto.get(auto.size() - 2);
        if (newest.size() < previous.size() * SHRINK_GUARD) {
            LOG.warn("Not pruning {}: newest snapshot ({} bytes) is less than half the previous one ({} bytes)",
                    world, newest.size(), previous.size());
            return List.of();
        }
        String latest = latest(world).map(LatestPointer::key).orElse("");
        List<String> doomed = auto.subList(0, auto.size() - keep).stream()
                .map(s -> s.key().toKey()).filter(k -> !k.equals(latest)).toList();
        store.delete(doomed);
        LOG.info("Pruned {} old auto snapshots of {}", doomed.size(), world);
        return doomed;
    }

    /** Server-side copy of a snapshot to another reason (e.g. pre-update, manual). Metadata is kept. */
    public SnapshotKey copy(SnapshotKey source, Reason reason, Instant now, Optional<String> label) throws IOException {
        SnapshotKey dest = new SnapshotKey(serverName, source.world(), reason, now, source.minecraftVersion());
        Map<String, String> tags = label.map(l -> Map.of(REASON_TAG, dest.reasonTag(), LABEL_TAG, l))
                .orElse(Map.of(REASON_TAG, dest.reasonTag()));
        store.copy(source.toKey(), dest.toKey(), tags);
        return dest;
    }

    public Optional<LatestPointer> latest(WorldId world) throws IOException {
        Optional<byte[]> raw = store.getBytes(SnapshotKey.worldPrefix(serverName, world) + "LATEST.json");
        return raw.isPresent() ? Optional.of(Json.read(raw.get(), LatestPointer.class)) : Optional.empty();
    }

    public void setLatest(WorldId world, LatestPointer pointer) throws IOException {
        store.putBytes(SnapshotKey.worldPrefix(serverName, world) + "LATEST.json", Json.write(pointer), "application/json");
    }

    public Optional<WorldMetadata> metadata(WorldId world) throws IOException {
        Optional<byte[]> raw = store.getBytes(SnapshotKey.worldPrefix(serverName, world) + "WORLD.json");
        return raw.isPresent() ? Optional.of(Json.read(raw.get(), WorldMetadata.class)) : Optional.empty();
    }

    public void setMetadata(WorldId world, WorldMetadata meta) throws IOException {
        store.putBytes(SnapshotKey.worldPrefix(serverName, world) + "WORLD.json", Json.write(meta), "application/json");
    }

    /** Downloads a snapshot and verifies its SHA-256 against the value recorded at upload. */
    public void download(SnapshotKey key, Path dest) throws IOException {
        Map<String, String> meta = store.download(key.toKey(), dest);
        String expected = meta.get(META_SHA256);
        if (expected == null) {
            throw new IOException("Snapshot " + key.toKey() + " has no checksum metadata");
        }
        String actual = WorldArchiver.sha256(dest);
        if (!expected.equals(actual)) {
            throw new IOException("Snapshot " + key.toKey() + " is corrupt (checksum mismatch)");
        }
    }
}
