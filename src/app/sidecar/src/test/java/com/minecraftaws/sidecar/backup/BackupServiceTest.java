package com.minecraftaws.sidecar.backup;

import static com.minecraftaws.sidecar.TestWorlds.t;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.minecraftaws.common.aws.Parameters;
import com.minecraftaws.common.fakes.FakeRcon;
import com.minecraftaws.common.fakes.InMemoryObjectStore;
import com.minecraftaws.common.fakes.InMemoryParameters;
import com.minecraftaws.common.fakes.RecordingNotifier;
import com.minecraftaws.common.snapshot.SnapshotKey.Reason;
import com.minecraftaws.common.snapshot.SnapshotStore;
import com.minecraftaws.common.snapshot.WorldArchiver;
import com.minecraftaws.common.snapshot.WorldId;
import com.minecraftaws.sidecar.MutableClock;
import com.minecraftaws.sidecar.TestWorlds;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BackupServiceTest {

    private static final WorldId MAIN = WorldId.parse("main-26.3");

    @TempDir
    Path tmp;

    private Path data;
    private InMemoryObjectStore s3;
    private SnapshotStore store;
    private InMemoryParameters params;
    private FakeRcon rcon;
    private RecordingNotifier notifier;
    private MutableClock clock;
    private ByteArrayOutputStream metricsOut;
    private BackupService service;

    @BeforeEach
    void setUp() throws IOException {
        data = tmp.resolve("data");
        TestWorlds.writeWorld(data, "live");
        Files.writeString(data.resolve(".world-id"), "main-26.3");
        s3 = new InMemoryObjectStore();
        store = new SnapshotStore(s3, "friends");
        params = InMemoryParameters.defaults();
        rcon = new FakeRcon();
        notifier = new RecordingNotifier();
        clock = new MutableClock(t(0));
        metricsOut = new ByteArrayOutputStream();
        service = newService();
    }

    private BackupService newService() throws IOException {
        return new BackupService(TestWorlds.config(data), () -> rcon, store, params, notifier,
                new Metrics("friends", new PrintStream(metricsOut, true, StandardCharsets.UTF_8), clock), clock);
    }

    private void minutes(int n) {
        for (int i = 0; i < n; i++) {
            clock.advance(Duration.ofMinutes(1));
            service.tick();
        }
    }

    @Test
    void autoSnapshotEvery15MinutesUsesTheSafeSaveSequence() throws IOException {
        rcon.playersOnline = 2;
        minutes(15);

        assertThat(store.list(MAIN, Reason.AUTO)).hasSize(1);
        assertThat(rcon.commands).containsSubsequence("save-off", "save-all flush", "save-on");
        assertThat(store.latest(MAIN)).isPresent();
        assertThat(store.metadata(MAIN).orElseThrow().lastPlayedAt()).isEqualTo(t(15));
        assertThat(s3.objects.get(store.list(MAIN, Reason.AUTO).get(0).key().toKey()).tags())
                .containsEntry("snapshot-reason", "auto");
    }

    @Test
    void worldFilesAreArchivedWhileSavingIsOff() throws IOException {
        rcon.playersOnline = 1;
        boolean[] savingOffDuringFlush = {false};
        rcon.onSaveAllFlush = () -> savingOffDuringFlush[0] = rcon.commands.getLast().equals("save-all flush")
                && rcon.commands.contains("save-off") && !rcon.commands.contains("save-on");
        minutes(15);
        assertThat(savingOffDuringFlush[0]).isTrue();
    }

    @Test
    void saveOnRunsEvenWhenTheFlushFails() {
        rcon.failOn = "save-all";
        assertThatThrownBy(() -> service.snapshot(Reason.AUTO, Optional.empty(), true)).isInstanceOf(IOException.class);
        assertThat(rcon.commands).containsSubsequence("save-off", "save-all flush", "save-on");
    }

    @Test
    void keepsOnlyTheNewestFourAutoSnapshots() throws IOException {
        rcon.playersOnline = 1;
        minutes(15 * 6);
        assertThat(store.list(MAIN, Reason.AUTO)).hasSize(4);
    }

    @Test
    void skipsSnapshotsWhileNobodyHasPlayed() throws IOException {
        rcon.playersOnline = 0;
        minutes(15);
        assertThat(store.list(MAIN, Reason.AUTO)).hasSize(1); // the first one of a session is always taken
        minutes(30);
        assertThat(store.list(MAIN, Reason.AUTO)).hasSize(1);
        rcon.playersOnline = 1;
        minutes(15);
        assertThat(store.list(MAIN, Reason.AUTO)).hasSize(2);
    }

    @Test
    void shutdownKicksPlayersAndSnapshotsWithSavingLeftOff() throws IOException {
        rcon.playersOnline = 3;
        minutes(2);
        service.shutdown();

        assertThat(store.list(MAIN, Reason.SHUTDOWN)).hasSize(1);
        int kick = rcon.commands.indexOf("kick @a The server is closing (world saved and backed up).");
        assertThat(kick).isGreaterThanOrEqualTo(0);
        assertThat(rcon.commands.subList(kick, rcon.commands.size())).containsSubsequence("save-off", "save-all flush")
                .doesNotContain("save-on");
        assertThat(store.latest(MAIN).orElseThrow().key()).contains("/shutdown/");
        service.shutdown(); // idempotent
        assertThat(store.list(MAIN, Reason.SHUTDOWN)).hasSize(1);
    }

    @Test
    void shutdownStillArchivesWhenTheServerIsAlreadyGone() throws IOException {
        rcon.failOn = ""; // every command fails
        service.shutdown();
        assertThat(store.list(MAIN, Reason.SHUTDOWN)).hasSize(1);
        assertThat(notifier.messages).isEmpty();
    }

    @Test
    void failedShutdownSnapshotAlertsTheOperator() throws IOException {
        WorldArchiver.deleteTree(data.resolve("world"));
        service.shutdown();
        assertThat(notifier.messages).singleElement().satisfies(m -> assertThat(m.subject()).contains("final backup failed"));
    }

    @Test
    void manualSnapshotRequestIsHandledOnceAndReset() throws IOException {
        params.put(Parameters.SNAPSHOT_REQUEST, "2026-11-27T19-05-00Z|before-nether");
        minutes(1);

        var manual = store.list(MAIN, Reason.MANUAL);
        assertThat(manual).hasSize(1);
        assertThat(s3.objects.get(manual.get(0).key().toKey()).tags()).containsEntry("label", "before-nether");
        assertThat(params.get(Parameters.SNAPSHOT_REQUEST)).isEqualTo("none");
        assertThat(rcon.commands).contains("say World saved (before-nether)");
        minutes(1);
        assertThat(store.list(MAIN, Reason.MANUAL)).hasSize(1);
    }

    @Test
    void staleSnapshotRequestFromBeforeStartIsCleared() throws IOException {
        params.put(Parameters.SNAPSHOT_REQUEST, "old|x");
        service = newService();
        assertThat(params.get(Parameters.SNAPSHOT_REQUEST)).isEqualTo("none");
    }

    @Test
    void playerChangesAreAppliedLive() {
        params.put(Parameters.WHITELIST, "Alice,Carol");
        params.put(Parameters.OPS, "Carol");
        minutes(1);

        assertThat(rcon.commands).contains("whitelist add Carol", "whitelist remove Bob", "deop Alice", "op Carol", "whitelist reload");
        rcon.commands.clear();
        minutes(1);
        assertThat(rcon.commands).noneMatch(c -> c.startsWith("whitelist") || c.startsWith("op ") || c.startsWith("deop"));
    }

    @Test
    void recordsTheRealSeedOnce() throws IOException {
        rcon.extra = c -> c.equals("seed") ? "Seed: [-987]" : "";
        rcon.playersOnline = 1;
        minutes(30);
        assertThat(store.metadata(MAIN).orElseThrow().seed()).isEqualTo("-987");
        assertThat(rcon.commands.stream().filter("seed"::equals)).hasSize(1);
    }

    @Test
    void emitsMetricsEveryMinute() {
        rcon.playersOnline = 2;
        minutes(1);
        String out = metricsOut.toString(StandardCharsets.UTF_8);
        assertThat(out).contains("\"Namespace\":\"Minecraft\"").contains("\"PlayersOnline\":2").contains("\"TickTimeMs\":12.3")
                .contains("\"Server\":\"friends\"");
        assertThat(out.lines()).allSatisfy(l -> assertThat(l).startsWith("{\"_aws\""));
    }

    @Test
    void twoFailuresInARowAlertOnce() {
        rcon.failOn = "save-all";
        rcon.playersOnline = 1;
        minutes(15 * 3);
        assertThat(notifier.messages).hasSize(1).allSatisfy(m -> assertThat(m.subject()).contains("failing"));
    }

    @Test
    void refusesToRunAgainstTheWrongWorld() throws IOException {
        Files.writeString(data.resolve(".world-id"), "creative-26.1");
        assertThatThrownBy(this::newService).hasMessageContaining("does not match");
    }
}
