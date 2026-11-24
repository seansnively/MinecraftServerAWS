package com.minecraftaws.common.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.minecraftaws.common.rcon.RconClient;
import com.minecraftaws.common.rcon.RconPacket;
import com.minecraftaws.common.snapshot.WorldArchiver;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * Runs the pinned itzg/minecraft-server image (real vanilla server) and exercises what the sidecar relies on.
 * Needs Docker (Colima) and internet (the image downloads the server jar). Run with: ./gradlew integrationTest
 */
@Tag("integration")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RealServerIT {

    static final String IMAGE = "itzg/minecraft-server:2026.11.0-java25";
    static final String VERSION = "26.3";
    static final String PASSWORD = "integration-test";

    static Path data;
    static GenericContainer<?> server;

    @BeforeAll
    @SuppressWarnings({"resource", "deprecation"}) // a host bind mount is exactly what this test needs
    static void start() throws IOException {
        // Under the project dir: Colima only shares $HOME with the VM, not the system temp dir.
        Path base = Files.createDirectories(Path.of("build", "it-data").toAbsolutePath());
        data = Files.createTempDirectory(base, "mc");
        Files.setPosixFilePermissions(data, java.nio.file.attribute.PosixFilePermissions.fromString("rwxrwxrwx"));
        // What the restore container writes; the image must keep it.
        Files.writeString(data.resolve("server.properties"), "gamemode=creative\nlevel-seed=12345\n");
        Files.setPosixFilePermissions(data.resolve("server.properties"),
                java.nio.file.attribute.PosixFilePermissions.fromString("rw-rw-rw-"));
        server = new GenericContainer<>(DockerImageName.parse(IMAGE))
                .withEnv("EULA", "TRUE")
                .withEnv("TYPE", "VANILLA")
                .withEnv("VERSION", VERSION)
                .withEnv("MEMORY", "1G")
                .withEnv("RCON_PASSWORD", PASSWORD)
                .withEnv("ONLINE_MODE", "TRUE")
                .withEnv("ENABLE_WHITELIST", "TRUE")
                .withEnv("ENFORCE_WHITELIST", "TRUE")
                .withEnv("LEVEL_TYPE", "minecraft:flat") // fast world generation
                .withEnv("UID", "1000").withEnv("GID", "1000")
                .withFileSystemBind(data.toString(), "/data")
                .withExposedPorts(25565, 25575)
                .waitingFor(Wait.forLogMessage(".*Done \\(.*\\)! For help, type \"help\".*\\n", 1)
                        .withStartupTimeout(Duration.ofMinutes(8)));
        server.start();
    }

    @AfterAll
    static void stop() throws IOException {
        if (server != null) {
            server.stop();
        }
        if (data != null) {
            WorldArchiver.deleteTree(data);
        }
    }

    private RconClient rcon() throws IOException {
        return RconClient.connect(server.getHost(), server.getMappedPort(25575), PASSWORD, Duration.ofSeconds(5), Duration.ofSeconds(90));
    }

    @Test
    @Order(1)
    void listRepliesInTheFormatTheSidecarParses() throws IOException {
        try (RconClient c = rcon()) {
            assertThat(c.command("list")).startsWith("There are 0 of a max of");
        }
    }

    @Test
    @Order(2)
    void gameModeAndSeedFromServerPropertiesAreKept() throws IOException {
        try (RconClient c = rcon()) {
            assertThat(c.command("seed")).contains("Seed: [12345]");
            assertThat(c.command("defaultgamemode creative")).containsIgnoringCase("creative");
        }
        assertThat(Files.readString(data.resolve("server.properties"))).contains("gamemode=creative", "log-ips=true");
    }

    @Test
    @Order(2)
    void longRepliesAreReassembledFromSeveralPackets() throws IOException {
        try (RconClient c = rcon()) {
            String help = c.command("help");
            assertThat(help.length()).isGreaterThan(4096); // spans several RCON packets
            assertThat(help).contains("/whitelist").contains("/save-all");
            assertThat(c.command("list")).startsWith("There are"); // stream still in sync afterwards
        }
    }

    @Test
    @Order(3)
    void saveSequenceRepliesMatchWhatTheSidecarExpects() throws IOException {
        try (RconClient c = rcon()) {
            assertThat(c.command("save-off").toLowerCase()).contains("saving");
            assertThat(c.command("save-all flush")).contains("Saved the game");
            assertThat(c.command("save-on").toLowerCase()).contains("saving");
        }
    }

    @Test
    @Order(4)
    void worldArchivedDuringSaveOffIsComplete() throws IOException {
        Path archive = data.getParent().resolve("it-world.tar.gz");
        try (RconClient c = rcon()) {
            c.command("save-off");
            c.command("save-all flush");
            WorldArchiver.Result r = WorldArchiver.archive(data, "world", archive);
            c.command("save-on");
            assertThat(r.files()).isGreaterThan(3);
        }
        Path out = data.getParent().resolve("it-extract-" + System.nanoTime());
        WorldArchiver.extract(archive, out);
        assertThat(out.resolve("world/level.dat")).exists();
        WorldArchiver.deleteTree(out);
        Files.deleteIfExists(archive);
    }

    @Test
    @Order(7)
    void pipelinedPacketsCloseTheConnectionButSequentialOnesWork() throws IOException {
        // Why RconClient sends one packet at a time and detects the end of a reply by payload length.
        try (java.net.Socket s = new java.net.Socket(server.getHost(), server.getMappedPort(25575))) {
            s.setSoTimeout(5000);
            var in = new java.io.BufferedInputStream(s.getInputStream());
            var out = s.getOutputStream();
            out.write(new RconPacket(1, RconPacket.TYPE_LOGIN, PASSWORD).encode());
            RconPacket.read(in);
            out.write(new RconPacket(2, RconPacket.TYPE_COMMAND, "list").encode());
            assertThat(RconPacket.read(in).payload()).startsWith("There are");
            out.write(new RconPacket(3, 200, "").encode());
            assertThat(RconPacket.read(in).payload()).isEqualTo("Unknown request c8");

            // Two packets in one write (command + sentinel): the 26.x server drops the connection.
            byte[] a = new RconPacket(4, RconPacket.TYPE_COMMAND, "list").encode();
            byte[] b = new RconPacket(5, 200, "").encode();
            byte[] both = java.util.Arrays.copyOf(a, a.length + b.length);
            System.arraycopy(b, 0, both, a.length, b.length);
            out.write(both);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> {
                RconPacket.read(in);
                RconPacket.read(in);
            }).isInstanceOf(java.io.EOFException.class);
        }
    }

    @Test
    @Order(5)
    void tickQueryReportsAverageTickTime() throws IOException {
        try (RconClient c = rcon()) {
            assertThat(c.command("tick query")).containsPattern("Average time per tick: [0-9.]+ms");
        }
    }

    @Test
    @Order(6)
    void whitelistCommandsWork() throws IOException {
        try (RconClient c = rcon()) {
            assertThat(c.command("whitelist add Notch")).containsAnyOf("Added Notch to the whitelist", "already whitelisted");
            assertThat(c.command("whitelist remove Notch")).contains("Removed Notch from the whitelist");
            assertThat(c.command("whitelist reload")).contains("Reloaded the whitelist");
        }
    }
}
