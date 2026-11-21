package com.minecraftaws.sidecar.update;

import static com.minecraftaws.sidecar.TestWorlds.snapshot;
import static com.minecraftaws.sidecar.TestWorlds.t;
import static org.assertj.core.api.Assertions.assertThat;

import com.minecraftaws.common.aws.Parameters;
import com.minecraftaws.common.fakes.FakeMojang;
import com.minecraftaws.common.fakes.InMemoryObjectStore;
import com.minecraftaws.common.fakes.InMemoryParameters;
import com.minecraftaws.common.fakes.RecordingNotifier;
import com.minecraftaws.common.snapshot.SnapshotKey.Reason;
import com.minecraftaws.common.snapshot.SnapshotStore;
import com.minecraftaws.common.snapshot.WorldId;
import com.minecraftaws.sidecar.MutableClock;
import com.minecraftaws.sidecar.update.UpdateCommand.Outcome;
import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UpdateCommandTest {

    private static final WorldId MAIN = WorldId.parse("main-26.3");

    @TempDir
    Path tmp;

    private InMemoryObjectStore s3;
    private SnapshotStore store;
    private InMemoryParameters params;
    private FakeMojang mojang;
    private RecordingNotifier notifier;

    @BeforeEach
    void setUp() {
        s3 = new InMemoryObjectStore();
        store = new SnapshotStore(s3, "friends");
        params = InMemoryParameters.defaults();
        mojang = new FakeMojang();
        notifier = new RecordingNotifier();
    }

    private Outcome run(String policy) {
        return new UpdateCommand(store, params, mojang, notifier, new MutableClock(t(60)), policy, 25).run();
    }

    @Test
    void upToDateDoesNothing() {
        mojang.latest = "26.3";
        assertThat(run("auto")).isEqualTo(Outcome.UP_TO_DATE);
        assertThat(params.writes).isEmpty();
    }

    @Test
    void autoBacksUpThenBumpsTheVersion() throws IOException {
        snapshot(store, tmp, MAIN, Reason.SHUTDOWN, "26.3", t(0), "w");
        mojang.latest = "26.4";

        assertThat(run("auto")).isEqualTo(Outcome.UPDATED);

        var pre = store.list(MAIN, Reason.PRE_UPDATE);
        assertThat(pre).singleElement().satisfies(s -> assertThat(s.key().minecraftVersion()).isEqualTo("26.3"));
        assertThat(s3.objects.get(pre.get(0).key().toKey()).tags()).containsEntry("label", "before-26.4");
        assertThat(params.get(Parameters.VERSION)).isEqualTo("26.4");
        assertThat(notifier.messages).singleElement().satisfies(m -> {
            assertThat(m.subject()).isEqualTo("Minecraft updated to 26.4");
            assertThat(m.body()).contains(pre.get(0).key().toKey());
        });
    }

    @Test
    void neverPlayedWorldUpdatesWithoutABackup() {
        mojang.latest = "26.4";
        assertThat(run("auto")).isEqualTo(Outcome.UPDATED);
        assertThat(params.get(Parameters.VERSION)).isEqualTo("26.4");
    }

    @Test
    void holdVersionPausesUpdates() {
        params.put(Parameters.HOLD_VERSION, "true");
        mojang.latest = "26.4";
        assertThat(run("auto")).isEqualTo(Outcome.HELD);
        assertThat(params.get(Parameters.VERSION)).isEqualTo("26.3");
    }

    @Test
    void pinnedPolicyNeverChecks() {
        mojang.down = true;
        assertThat(run("pinned")).isEqualTo(Outcome.PINNED);
    }

    @Test
    void notifyPolicyOnlyEmails() {
        mojang.latest = "26.4";
        assertThat(run("notify")).isEqualTo(Outcome.NOTIFIED);
        assertThat(params.get(Parameters.VERSION)).isEqualTo("26.3");
        assertThat(notifier.messages).singleElement().satisfies(m -> assertThat(m.subject()).contains("26.4 is available"));
    }

    @Test
    void releaseNeedingNewerJavaIsSkippedWithAnAlert() {
        mojang.latest = "27.1";
        mojang.javaMajor = 27;
        assertThat(run("auto")).isEqualTo(Outcome.NEEDS_NEWER_JAVA);
        assertThat(params.get(Parameters.VERSION)).isEqualTo("26.3");
    }

    @Test
    void mojangOutageKeepsTheCurrentVersion() {
        mojang.down = true;
        assertThat(run("auto")).isEqualTo(Outcome.FAILED);
        assertThat(params.writes).isEmpty();
    }

    @Test
    void neverDowngrades() {
        params.put(Parameters.VERSION, "26.5");
        params.writes.clear();
        mojang.latest = "26.4";
        assertThat(run("auto")).isEqualTo(Outcome.UP_TO_DATE);
        assertThat(params.writes).isEmpty();
    }
}
