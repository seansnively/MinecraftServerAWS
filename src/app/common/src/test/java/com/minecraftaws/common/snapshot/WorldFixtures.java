package com.minecraftaws.common.snapshot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

/** Builds a small fake world directory for archive tests. */
final class WorldFixtures {

    private WorldFixtures() {}

    static Path world(Path dataDir) throws IOException {
        Path w = dataDir.resolve("world");
        Files.createDirectories(w.resolve("dimensions/minecraft/overworld/region"));
        Files.createDirectories(w.resolve("players/data"));
        Files.writeString(w.resolve("level.dat"), "level");
        Files.writeString(w.resolve("session.lock"), "lock");
        Files.writeString(w.resolve("players/data/alice.dat"), "alice");
        byte[] region = new byte[(int) (WorldArchiver.BUFFER_LIMIT + 1024)]; // > buffer limit: streamed path
        new Random(42).nextBytes(region);
        Files.write(w.resolve("dimensions/minecraft/overworld/region/r.0.0.mca"), region);
        return w;
    }
}
