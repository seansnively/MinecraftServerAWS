package com.minecraftaws.common.rcon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** RconClient against a tiny in-process server that speaks the protocol like vanilla Minecraft. */
class RconClientTest {

    private ServerSocket server;
    private final List<String> received = new CopyOnWriteArrayList<>();

    /**
     * Starts a fake server; {@code longReply} > 0 answers "list" with that many 4096-byte packets plus a short tail.
     * Like Minecraft 26.x, it drops the connection on unknown packet types.
     */
    private int startServer(String password, int longReply) throws IOException {
        server = new ServerSocket(0);
        Thread t = new Thread(() -> {
            try (Socket s = server.accept()) {
                InputStream in = new BufferedInputStream(s.getInputStream());
                OutputStream out = s.getOutputStream();
                RconPacket login = RconPacket.read(in);
                boolean ok = login.payload().equals(password);
                out.write(new RconPacket(ok ? login.requestId() : -1, RconPacket.TYPE_COMMAND, "").encode());
                while (ok) {
                    RconPacket p = RconPacket.read(in);
                    received.add(p.type() + ":" + p.payload());
                    if (p.type() != RconPacket.TYPE_COMMAND) {
                        return; // 26.x behaviour: unknown type -> disconnect
                    } else if (p.payload().equals("list") && longReply > 0) {
                        for (int i = 0; i < longReply; i++) {
                            out.write(new RconPacket(p.requestId(), RconPacket.TYPE_RESPONSE, String.valueOf((char) ('a' + i)).repeat(4096)).encode());
                        }
                        out.write(new RconPacket(p.requestId(), RconPacket.TYPE_RESPONSE, "end").encode());
                    } else if (p.payload().equals("exact")) {
                        out.write(new RconPacket(p.requestId(), RconPacket.TYPE_RESPONSE, "x".repeat(4096)).encode());
                    } else {
                        out.write(new RconPacket(p.requestId(), RconPacket.TYPE_RESPONSE, "ok:" + p.payload()).encode());
                    }
                    out.flush();
                }
            } catch (IOException ignored) {
                // client closed
            }
        });
        t.setDaemon(true);
        t.start();
        return server.getLocalPort();
    }

    @AfterEach
    void stop() throws IOException {
        if (server != null) {
            server.close();
        }
    }

    private RconClient connect(int port, String password) throws IOException {
        return RconClient.connect("127.0.0.1", port, password, Duration.ofSeconds(2), Duration.ofSeconds(2));
    }

    @Test
    void logsInAndRunsCommands() throws IOException {
        try (RconClient c = connect(startServer("secret", 0), "secret")) {
            assertThat(c.command("save-off")).isEqualTo("ok:save-off");
            assertThat(c.command("say hi")).isEqualTo("ok:say hi");
        }
        assertThat(received).containsExactly("2:save-off", "2:say hi");
    }

    @Test
    void joinsMultiPacketReplies() throws IOException {
        try (RconClient c = connect(startServer("secret", 3), "secret")) {
            String reply = c.command("list");
            assertThat(reply).hasSize(3 * 4096 + 3).startsWith("aaaa").endsWith("cccend");
            assertThat(c.command("ping")).isEqualTo("ok:ping"); // stream still in sync
        }
    }

    @Test
    void replyOfExactlyOneFullPacketEndsAfterAShortWait() throws IOException {
        try (RconClient c = connect(startServer("secret", 0), "secret")) {
            assertThat(c.command("exact")).hasSize(4096);
            assertThat(c.command("ping")).isEqualTo("ok:ping");
        }
    }

    @Test
    void wrongPasswordFails() throws IOException {
        int port = startServer("secret", 0);
        assertThatThrownBy(() -> connect(port, "nope")).isInstanceOf(IOException.class).hasMessageContaining("wrong password");
    }

    @Test
    void refusedConnectionFailsFast() throws IOException {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        int closed = port;
        assertThatThrownBy(() -> connect(closed, "x")).isInstanceOf(IOException.class);
    }
}
