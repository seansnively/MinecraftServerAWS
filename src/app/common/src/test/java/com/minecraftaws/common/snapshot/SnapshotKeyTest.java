package com.minecraftaws.common.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.minecraftaws.common.snapshot.SnapshotKey.Reason;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class SnapshotKeyTest {

    private static final Instant T = Instant.parse("2026-11-21T19:45:00.123Z");
    private static final WorldId MAIN = WorldId.parse("main-26.3");

    @Test
    void formatsSortableUtcKey() {
        var key = new SnapshotKey("friends", MAIN, Reason.AUTO, T, "26.3");

        assertThat(key.toKey()).isEqualTo("worlds/friends/main-26.3/auto/2026-11-21T19-45-00Z_26.3.tar.gz");
        assertThat(key.reasonTag()).isEqualTo("auto");
    }

    @ParameterizedTest
    @EnumSource(Reason.class)
    void roundTripsEveryReason(Reason reason) {
        var key = new SnapshotKey("friends", MAIN, reason, T, "26.4-pre1");

        assertThat(SnapshotKey.parse(key.toKey())).contains(key);
    }

    @Test
    void preUpdatePrefixUsesHyphen() {
        assertThat(SnapshotKey.prefix("friends", MAIN, Reason.PRE_UPDATE)).isEqualTo("worlds/friends/main-26.3/pre-update/");
        assertThat(SnapshotKey.worldPrefix("friends", MAIN)).isEqualTo("worlds/friends/main-26.3/");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "worlds/friends/main-26.3/LATEST.json",
            "worlds/friends/main-26.3/WORLD.json",
            "worlds/friends/main-26.3/auto/2026-11-21T19-45-00Z_26.3.zip",
            "worlds/friends/main-26.3/other/2026-11-21T19-45-00Z_26.3.tar.gz",
            "worlds/friends/main-26.3/auto/2026-11-21T19:45:00Z_26.3.tar.gz",
            "worlds/friends/auto/2026-11-21T19-45-00Z_26.3.tar.gz",
            "worlds/friends/_trash/main-26.3/auto/2026-11-21T19-45-00Z_26.3.tar.gz",
            "something/else"
    })
    void ignoresForeignKeys(String key) {
        assertThat(SnapshotKey.parse(key)).isEmpty();
    }

    @Test
    void sortsOldestFirstAndMatchesLexicalKeyOrder() {
        var newer = new SnapshotKey("friends", MAIN, Reason.AUTO, T.plusSeconds(900), "26.3");
        var older = new SnapshotKey("friends", MAIN, Reason.AUTO, T, "26.3");
        List<SnapshotKey> keys = new ArrayList<>(List.of(newer, older));

        Collections.sort(keys);

        assertThat(keys).containsExactly(older, newer);
        assertThat(older.toKey()).isLessThan(newer.toKey());
    }

    @Test
    void worldUpgradedToNewerVersionKeepsItsIdButRecordsSnapshotVersion() {
        var key = new SnapshotKey("friends", MAIN, Reason.AUTO, T, "26.4");

        assertThat(key.toKey()).isEqualTo("worlds/friends/main-26.3/auto/2026-11-21T19-45-00Z_26.4.tar.gz");
        assertThat(SnapshotKey.parse(key.toKey())).contains(key);
    }

    @Test
    void rejectsUnsafeVersionStrings() {
        assertThatThrownBy(() -> new SnapshotKey("friends", MAIN, Reason.AUTO, T, "../../etc"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
