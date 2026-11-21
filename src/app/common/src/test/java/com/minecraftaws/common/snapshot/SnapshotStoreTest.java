package com.minecraftaws.common.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.minecraftaws.common.fakes.InMemoryObjectStore;
import com.minecraftaws.common.snapshot.SnapshotKey.Reason;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SnapshotStoreTest {

    private static final WorldId MAIN = WorldId.parse("main-26.3");
    private static final Instant T0 = Instant.parse("2026-11-27T19:00:00Z");

    @TempDir
    Path tmp;

    private InMemoryObjectStore s3;
    private SnapshotStore store;
    private Path archive;
    private WorldArchiver.Result result;

    @BeforeEach
    void setUp() throws IOException {
        s3 = new InMemoryObjectStore();
        store = new SnapshotStore(s3, "friends");
        Path data = tmp.resolve("data");
        WorldFixtures.world(data);
        archive = tmp.resolve("a.tar.gz");
        result = WorldArchiver.archive(data, "world", archive);
    }

    private SnapshotKey upload(Reason reason, int minutes) throws IOException {
        return store.upload(MAIN, reason, "26.3", archive, result, T0.plusSeconds(60L * minutes), Optional.empty());
    }

    @Test
    void uploadTagsRecordsMetadataAndMovesLatest() throws IOException {
        SnapshotKey key = upload(Reason.AUTO, 0);

        var obj = s3.objects.get(key.toKey());
        assertThat(obj.tags()).containsEntry("snapshot-reason", "auto");
        assertThat(obj.metadata()).containsEntry("sha256", result.sha256()).containsEntry("mc-version", "26.3")
                .containsEntry("world", "main-26.3");
        assertThat(store.latest(MAIN)).get().extracting(LatestPointer::key).isEqualTo(key.toKey());
        assertThat(new String(s3.objects.get("worlds/friends/main-26.3/LATEST.json").data())).contains("\n  \"key\" : ");
    }

    @Test
    void anUploadThatFailsVerificationDoesNotMoveLatest() throws IOException {
        SnapshotKey good = upload(Reason.AUTO, 0);
        s3.corruptNextUpload = true;

        assertThatThrownBy(() -> upload(Reason.AUTO, 15)).hasMessageContaining("failed verification");
        assertThat(store.latest(MAIN).get().key()).isEqualTo(good.toKey());
    }

    @Test
    void pruneKeepsTheNewestFourAutoSnapshotsOnly() throws IOException {
        for (int i = 0; i < 6; i++) {
            upload(Reason.AUTO, 15 * i);
        }
        upload(Reason.SHUTDOWN, 100);

        var deleted = store.pruneAuto(MAIN, 4);

        assertThat(deleted).hasSize(2).allMatch(k -> k.contains("/auto/"));
        assertThat(store.list(MAIN, Reason.AUTO)).hasSize(4);
        assertThat(store.list(MAIN, Reason.SHUTDOWN)).hasSize(1);
        assertThat(store.list(MAIN, Reason.AUTO).get(0).key().takenAt()).isEqualTo(T0.plusSeconds(60L * 30));
    }

    @Test
    void pruneRefusesWhenTheNewestSnapshotShrankSuspiciously() throws IOException {
        for (int i = 0; i < 5; i++) {
            upload(Reason.AUTO, 15 * i);
        }
        Path tiny = tmp.resolve("tiny.tar.gz");
        Files.writeString(tiny, "x");
        store.upload(MAIN, Reason.AUTO, "26.3", tiny, new WorldArchiver.Result(WorldArchiver.sha256(tiny), 1, 1, 1),
                T0.plusSeconds(60L * 90), Optional.empty());

        assertThat(store.pruneAuto(MAIN, 4)).isEmpty();
        assertThat(store.list(MAIN, Reason.AUTO)).hasSize(6);
    }

    @Test
    void copyKeepsMetadataAndRetagsWithLabel() throws IOException {
        SnapshotKey src = upload(Reason.AUTO, 0);
        SnapshotKey dst = store.copy(src, Reason.PRE_UPDATE, T0.plusSeconds(3600), Optional.of("before-26.4"));

        var obj = s3.objects.get(dst.toKey());
        assertThat(dst.toKey()).contains("/pre-update/").endsWith("_26.3.tar.gz");
        assertThat(obj.tags()).containsEntry("snapshot-reason", "pre-update").containsEntry("label", "before-26.4");
        assertThat(obj.metadata()).containsEntry("sha256", result.sha256());
    }

    @Test
    void allNewestFirstSpansReasonsAndIgnoresPointers() throws IOException {
        upload(Reason.AUTO, 0);
        upload(Reason.SHUTDOWN, 30);
        upload(Reason.MANUAL, 10);

        assertThat(store.allNewestFirst(MAIN)).extracting(SnapshotKey::reason)
                .containsExactly(Reason.SHUTDOWN, Reason.MANUAL, Reason.AUTO);
    }

    @Test
    void downloadVerifiesTheChecksum() throws IOException {
        SnapshotKey key = upload(Reason.AUTO, 0);
        Path dest = tmp.resolve("dl.tar.gz");
        store.download(key, dest);
        assertThat(WorldArchiver.sha256(dest)).isEqualTo(result.sha256());

        var o = s3.objects.get(key.toKey());
        s3.objects.put(key.toKey(), new InMemoryObjectStore.Obj("tampered".getBytes(), o.metadata(), o.tags(), o.lastModified()));
        assertThatThrownBy(() -> store.download(key, dest)).hasMessageContaining("corrupt");
    }

    @Test
    void worldMetadataRoundTripsAndOnlyMovesLastVersionForward() throws IOException {
        WorldMetadata m = WorldMetadata.fresh(MAIN, "26.3", T0);
        store.setMetadata(MAIN, m.saved("26.4", true, false, T0.plusSeconds(60)));
        WorldMetadata read = store.metadata(MAIN).orElseThrow();

        assertThat(read.createdVersion()).isEqualTo("26.3");
        assertThat(read.lastVersion()).isEqualTo("26.4");
        assertThat(read.lastPlayedAt()).isEqualTo(T0.plusSeconds(60));
        assertThat(read.saved("26.3", false, true, T0.plusSeconds(120)).lastVersion()).isEqualTo("26.4");
        assertThat(new String(s3.objects.get("worlds/friends/main-26.3/WORLD.json").data()))
                .contains("\"lastVersion\" : \"26.4\"").contains("\"lastPlayedAt\" : \"2026-11-27T19:01:00Z\"");
    }
}
