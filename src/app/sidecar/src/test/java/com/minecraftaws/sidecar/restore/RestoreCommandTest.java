package com.minecraftaws.sidecar.restore;

import static com.minecraftaws.sidecar.TestWorlds.snapshot;
import static com.minecraftaws.sidecar.TestWorlds.t;
import static org.assertj.core.api.Assertions.assertThat;

import com.minecraftaws.common.aws.Parameters;
import com.minecraftaws.common.fakes.FakeMojang;
import com.minecraftaws.common.fakes.InMemoryObjectStore;
import com.minecraftaws.common.fakes.InMemoryParameters;
import com.minecraftaws.common.fakes.RecordingNotifier;
import com.minecraftaws.common.snapshot.SnapshotKey;
import com.minecraftaws.common.snapshot.SnapshotKey.Reason;
import com.minecraftaws.common.snapshot.SnapshotStore;
import com.minecraftaws.common.snapshot.WorldId;
import com.minecraftaws.common.snapshot.WorldMetadata;
import com.minecraftaws.sidecar.MutableClock;
import com.minecraftaws.sidecar.SidecarConfig;
import com.minecraftaws.sidecar.TestWorlds;
import com.minecraftaws.sidecar.players.UuidResolver;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RestoreCommandTest {

    private static final WorldId MAIN = WorldId.parse("main-26.3");

    @TempDir
    Path tmp;

    private Path data;
    private InMemoryObjectStore s3;
    private SnapshotStore store;
    private InMemoryParameters params;
    private FakeMojang mojang;
    private RecordingNotifier notifier;
    private AtomicInteger serviceStops;
    private SidecarConfig config;

    @BeforeEach
    void setUp() {
        data = tmp.resolve("data");
        s3 = new InMemoryObjectStore();
        store = new SnapshotStore(s3, "friends");
        params = InMemoryParameters.defaults();
        mojang = new FakeMojang();
        notifier = new RecordingNotifier();
        serviceStops = new AtomicInteger();
        config = TestWorlds.config(data);
    }

    private int restore() throws IOException {
        return new RestoreCommand(config, store, params, new UuidResolver(s3, "friends", mojang),
                serviceStops::incrementAndGet, notifier, new MutableClock(t(100))).run();
    }

    private String level() throws IOException {
        return Files.readString(data.resolve("world/level.dat"));
    }

    @Test
    void brandNewWorldIsLeftForMinecraftToGenerate() throws IOException {
        assertThat(restore()).isZero();

        assertThat(data.resolve("world")).doesNotExist();
        assertThat(data.resolve(".world-id")).hasContent("main-26.3");
        WorldMetadata meta = store.metadata(MAIN).orElseThrow();
        assertThat(meta.createdVersion()).isEqualTo("26.3");
        assertThat(meta.lastVersion()).isEqualTo("26.3");
    }

    @Test
    void restoresTheSnapshotLatestPointsTo() throws IOException {
        snapshot(store, tmp, MAIN, Reason.AUTO, "26.3", t(0), "old");
        snapshot(store, tmp, MAIN, Reason.SHUTDOWN, "26.3", t(30), "newest");

        assertThat(restore()).isZero();

        assertThat(level()).isEqualTo("newest");
        assertThat(data.resolve(".mc-work")).doesNotExist();
    }

    @Test
    void fallsBackToAnOlderSnapshotWhenTheNewestIsCorrupt() throws IOException {
        snapshot(store, tmp, MAIN, Reason.AUTO, "26.3", t(0), "older");
        SnapshotKey bad = snapshot(store, tmp, MAIN, Reason.SHUTDOWN, "26.3", t(30), "newest");
        var o = s3.objects.get(bad.toKey());
        s3.objects.put(bad.toKey(), new InMemoryObjectStore.Obj("garbage".getBytes(), o.metadata(), o.tags(), o.lastModified()));

        assertThat(restore()).isZero();

        assertThat(level()).isEqualTo("older");
        assertThat(notifier.messages).singleElement().satisfies(m -> assertThat(m.subject()).contains("older backup"));
    }

    @Test
    void turnsTheServerOffWhenNothingCanBeRestored() throws IOException {
        SnapshotKey bad = snapshot(store, tmp, MAIN, Reason.AUTO, "26.3", t(0), "x");
        var o = s3.objects.get(bad.toKey());
        s3.objects.put(bad.toKey(), new InMemoryObjectStore.Obj("garbage".getBytes(), o.metadata(), o.tags(), o.lastModified()));

        assertThat(restore()).isEqualTo(RestoreCommand.RESTORE_FAILED);
        assertThat(serviceStops).hasValue(1);
        assertThat(data.resolve("world")).doesNotExist();
    }

    @Test
    void restoresASpecificBackupAndThenResetsRestoreKey() throws IOException {
        SnapshotKey wanted = snapshot(store, tmp, MAIN, Reason.AUTO, "26.3", t(0), "wanted");
        snapshot(store, tmp, MAIN, Reason.AUTO, "26.3", t(15), "newer");
        params.put(Parameters.RESTORE_KEY, wanted.toKey());

        assertThat(restore()).isZero();

        assertThat(level()).isEqualTo("wanted");
        assertThat(params.get(Parameters.RESTORE_KEY)).isEqualTo("latest");
    }

    @Test
    void refusesAStrangersOrMissingRestoreKey() throws IOException {
        params.put(Parameters.RESTORE_KEY, "worlds/friends/other-26.3/auto/2026-11-27T19-00-00Z_26.3.tar.gz");
        assertThat(restore()).isEqualTo(RestoreCommand.RESTORE_FAILED);
        assertThat(serviceStops).hasValue(1);
    }

    @Test
    void downgradeGuardRefusesAWorldSavedOnANewerVersion() throws IOException {
        snapshot(store, tmp, MAIN, Reason.SHUTDOWN, "26.4", t(0), "upgraded");
        params.put(Parameters.VERSION, "26.3");

        assertThat(restore()).isEqualTo(RestoreCommand.REFUSED_DOWNGRADE);
        assertThat(serviceStops).hasValue(1);
        assertThat(notifier.messages).singleElement().satisfies(m -> assertThat(m.body()).contains("mc world load main-26.3"));
        assertThat(data.resolve("world")).doesNotExist();
    }

    @Test
    void downgradeGuardAlsoUsesWorldMetadata() throws IOException {
        store.setMetadata(MAIN, WorldMetadata.fresh(MAIN, "26.3", t(0)).saved("26.4", false, false, t(1)));
        assertThat(restore()).isEqualTo(RestoreCommand.REFUSED_DOWNGRADE);
    }

    @Test
    void keepsTheLocalWorldOnASameInstanceRestart() throws IOException {
        snapshot(store, tmp, MAIN, Reason.AUTO, "26.3", t(0), "from-s3");
        TestWorlds.writeWorld(data, "local-newer");
        Files.writeString(data.resolve(".world-id"), "main-26.3");

        assertThat(restore()).isZero();
        assertThat(level()).isEqualTo("local-newer");
    }

    @Test
    void replacesALeftoverWorldFromADifferentWorldId() throws IOException {
        snapshot(store, tmp, MAIN, Reason.AUTO, "26.3", t(0), "main");
        TestWorlds.writeWorld(data, "creative");
        Files.writeString(data.resolve(".world-id"), "creative-26.1");

        assertThat(restore()).isZero();
        assertThat(level()).isEqualTo("main");
        assertThat(data.resolve(".world-id")).hasContent("main-26.3");
    }

    @Test
    void rendersWhitelistAndOpsWithUuidsAndCachesThem() throws IOException {
        params.put(Parameters.WHITELIST, "Alice,Bob,Ghost");
        params.put(Parameters.OPS, "Alice,NotAllowed");
        mojang.overrides.put("Ghost", java.util.Optional.empty());

        assertThat(restore()).isZero();

        String wl = Files.readString(data.resolve("whitelist.json"));
        assertThat(wl).contains("\"name\" : \"Alice\"").contains(FakeMojang.uuidFor("Bob")).doesNotContain("Ghost");
        String ops = Files.readString(data.resolve("ops.json"));
        assertThat(ops).contains("Alice").contains("\"level\" : 4").doesNotContain("NotAllowed");
        assertThat(s3.objects).containsKey("worlds/friends/_meta/uuids.json");

        int lookups = mojang.lookups.size();
        mojang.down = true; // second start: cache only, no Mojang calls needed for known names
        assertThat(restore()).isZero();
        assertThat(mojang.lookups).hasSize(lookups + 1); // only Ghost (not cached) is retried
        assertThat(Files.readString(data.resolve("whitelist.json"))).contains("Bob");
    }

    @Test
    void newWorldGetsItsChosenModeAndSeedAndKeepsThemLater() throws IOException {
        params.put(Parameters.NEW_WORLD, "main-26.3|creative|-4242");
        assertThat(restore()).isZero();
        assertThat(data.resolve("server.properties")).hasContent("gamemode=creative\nlevel-seed=-4242\n");

        params.put(Parameters.NEW_WORLD, "other-26.3|survival|7");
        assertThat(restore()).isZero();
        assertThat(data.resolve("server.properties")).hasContent("gamemode=creative\nlevel-seed=-4242\n");
    }

    @Test
    void optionsMeantForAnotherWorldAreIgnored() throws IOException {
        params.put(Parameters.NEW_WORLD, "other-26.3|creative|7");
        assertThat(restore()).isZero();
        assertThat(data.resolve("server.properties")).hasContent("gamemode=survival\nlevel-seed=\n");
    }

    @Test
    void unsafeSeedIsRefused() throws IOException {
        params.put(Parameters.NEW_WORLD, "main-26.3|creative|1\nonline-mode=false");
        assertThat(restore()).isEqualTo(RestoreCommand.BAD_CONFIG);
    }

    @Test
    void anUpgradeCanBeUndoneByChoosingThePreUpdateBackup() throws IOException {
        SnapshotKey before = snapshot(store, tmp, MAIN, Reason.PRE_UPDATE, "26.3", t(0), "before");
        snapshot(store, tmp, MAIN, Reason.SHUTDOWN, "26.4", t(30), "after");
        store.setMetadata(MAIN, WorldMetadata.fresh(MAIN, "26.4", t(0)));
        params.put(Parameters.RESTORE_KEY, before.toKey());

        assertThat(restore()).isZero();
        assertThat(level()).isEqualTo("before");
        assertThat(store.metadata(MAIN).orElseThrow().lastVersion()).isEqualTo("26.3");
    }

    @Test
    void emptyPlayerListMeansNobodyCanJoin() throws IOException {
        params.put(Parameters.WHITELIST, "-");
        params.put(Parameters.OPS, "-");
        assertThat(restore()).isZero();
        assertThat(Files.readString(data.resolve("whitelist.json")).trim()).isEqualTo("[ ]");
    }

    @Test
    void invalidSettingsTurnTheServerOff() throws IOException {
        params.put(Parameters.ACTIVE_WORLD, "not a world");
        assertThat(restore()).isEqualTo(RestoreCommand.BAD_CONFIG);
        assertThat(serviceStops).hasValue(1);
    }
}
