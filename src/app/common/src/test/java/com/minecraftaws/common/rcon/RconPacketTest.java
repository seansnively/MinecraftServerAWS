package com.minecraftaws.common.rcon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import org.junit.jupiter.api.Test;

class RconPacketTest {

    @Test
    void encodesLittleEndianFrameWithTwoTrailingNuls() {
        byte[] bytes = new RconPacket(7, RconPacket.TYPE_COMMAND, "list").encode();

        assertThat(bytes).containsExactly(
                14, 0, 0, 0,          // length = 4 + 4 + 4 + 2
                7, 0, 0, 0,           // request id
                2, 0, 0, 0,           // type = command
                'l', 'i', 's', 't',
                0, 0);
    }

    @Test
    void roundTripsIncludingSectionSignColourCodes() throws IOException {
        RconPacket original = new RconPacket(42, RconPacket.TYPE_RESPONSE, "§aThere are 2 of a max of 10 players online");

        RconPacket decoded = RconPacket.read(new ByteArrayInputStream(original.encode()));

        assertThat(decoded).isEqualTo(original);
    }

    @Test
    void readsConsecutivePacketsFromOneStream() throws IOException {
        byte[] a = new RconPacket(1, 0, "first").encode();
        byte[] b = new RconPacket(2, 0, "second").encode();
        byte[] both = new byte[a.length + b.length];
        System.arraycopy(a, 0, both, 0, a.length);
        System.arraycopy(b, 0, both, a.length, b.length);
        var in = new ByteArrayInputStream(both);

        assertThat(RconPacket.read(in).payload()).isEqualTo("first");
        assertThat(RconPacket.read(in).payload()).isEqualTo("second");
    }

    @Test
    void rejectsOversizedCommands() {
        var packet = new RconPacket(1, RconPacket.TYPE_COMMAND, "x".repeat(RconPacket.MAX_COMMAND_BYTES + 1));

        assertThatThrownBy(packet::encode).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsInvalidFrameLength() {
        byte[] bogus = {(byte) 0xFF, (byte) 0xFF, 0, 0};

        assertThatThrownBy(() -> RconPacket.read(new ByteArrayInputStream(bogus)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("Invalid RCON frame length");
    }

    @Test
    void reportsClosedConnection() {
        assertThatThrownBy(() -> RconPacket.read(new ByteArrayInputStream(new byte[0])))
                .isInstanceOf(EOFException.class);
    }
}
