package com.minecraftaws.common.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class WorldIdTest {

    @ParameterizedTest
    @CsvSource({
            "main-26.3,              main,       26.3",
            "skyblock-26.4,          skyblock,   26.4",
            "my-world-2-26.3,        my-world-2, 26.3",
            "legacy-1.21.4,          legacy,     1.21.4",
            "test-26.4-rc1,          test,       26.4-rc1",
            "test-26.4-pre2,         test,       26.4-pre2",
            "bleeding-26.4-snapshot-10, bleeding, 26.4-snapshot-10",
            "a-26.3,                 a,          26.3"
    })
    void parsesNameAndCreatedVersion(String id, String name, String version) {
        WorldId world = WorldId.parse(id);

        assertThat(world.name()).isEqualTo(name);
        assertThat(world.createdVersion()).isEqualTo(version);
        assertThat(world.toString()).isEqualTo(id);
        assertThat(WorldId.PATTERN.matcher(id).matches()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"main", "26.3", "-26.3", "Main-26.3", "main-", "main-latest", "2fast-26.3",
            "main_world-26.3", "../x-26.3", "waytoolongworldnamefortheserver-26.3"})
    void rejectsInvalidIds(String id) {
        assertThatThrownBy(() -> WorldId.parse(id)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"bad name", "trailing-", "UPPER", ""})
    void rejectsInvalidNamesOnConstruction(String name) {
        assertThatThrownBy(() -> new WorldId(name, "26.3")).isInstanceOf(IllegalArgumentException.class);
    }
}
