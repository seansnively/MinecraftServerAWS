package com.minecraftaws.sidecar;

import static org.assertj.core.api.Assertions.assertThat;

import com.minecraftaws.sidecar.Main.Mode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MainTest {

    @ParameterizedTest
    @CsvSource({"restore,RESTORE", "BACKUP,BACKUP", "Update,UPDATE"})
    void parsesModesCaseInsensitively(String arg, Mode expected) {
        assertThat(Mode.parse(arg)).contains(expected);
    }

    @Test
    void rejectsMissingOrUnknownMode() throws Exception {
        assertThat(Main.run(new String[0])).isEqualTo(Main.EXIT_USAGE);
        assertThat(Main.run(new String[] {"explode"})).isEqualTo(Main.EXIT_USAGE);
        assertThat(Main.run(new String[] {"backup", "extra"})).isEqualTo(Main.EXIT_USAGE);
    }
}
