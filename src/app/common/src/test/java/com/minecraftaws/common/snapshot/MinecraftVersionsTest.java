package com.minecraftaws.common.snapshot;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MinecraftVersionsTest {

    @ParameterizedTest
    @CsvSource({
            "26.3,      26.4,     -1",
            "26.4,      26.3,      1",
            "26.3,      26.3,      0",
            "26.9,      26.10,    -1",
            "1.21.4,    26.1,     -1",
            "1.21,      1.21.0,    0",
            "26.4-rc1,  26.4,     -1",
            "26.4-pre1, 26.4-rc1, -1",
            "26.4,      26.3.1,    1"
    })
    void ordersVersions(String a, String b, int expected) {
        assertThat(Integer.signum(MinecraftVersions.compare(a, b))).isEqualTo(expected);
    }
}
