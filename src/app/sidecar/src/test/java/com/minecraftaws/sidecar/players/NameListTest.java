package com.minecraftaws.sidecar.players;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class NameListTest {

    @Test
    void parsesCommaListsAndTheEmptySentinel() {
        assertThat(NameList.parse("Alice,Bob")).containsExactly("Alice", "Bob");
        assertThat(NameList.parse(" Alice , ,bob,ALICE ")).containsExactly("Alice", "bob");
        assertThat(NameList.parse("-")).isEmpty();
        assertThat(NameList.parse("")).isEmpty();
        assertThat(NameList.parse(null)).isEmpty();
    }

    @Test
    void minusIgnoresCase() {
        assertThat(NameList.minus(List.of("Alice", "Bob"), List.of("alice"))).containsExactly("Bob");
    }
}
