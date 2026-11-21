package com.minecraftaws.common.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldArchiverTest {

    @TempDir
    Path tmp;

    @Test
    void roundTripsAWorldWithoutTheSessionLock() throws IOException {
        Path data = tmp.resolve("data");
        Path world = WorldFixtures.world(data);
        Path archive = tmp.resolve("w.tar.gz");

        WorldArchiver.Result r = WorldArchiver.archive(data, "world", archive);
        Path out = tmp.resolve("out");
        int files = WorldArchiver.extract(archive, out);

        assertThat(r.files()).isEqualTo(3);
        assertThat(files).isEqualTo(3);
        assertThat(r.sha256()).isEqualTo(WorldArchiver.sha256(archive)).hasSize(64);
        assertThat(r.compressedBytes()).isEqualTo(Files.size(archive));
        assertThat(out.resolve("world/level.dat")).hasContent("level");
        assertThat(out.resolve("world/players/data/alice.dat")).hasContent("alice");
        assertThat(out.resolve("world/session.lock")).doesNotExist();
        assertThat(Files.readAllBytes(out.resolve("world/dimensions/minecraft/overworld/region/r.0.0.mca")))
                .isEqualTo(Files.readAllBytes(world.resolve("dimensions/minecraft/overworld/region/r.0.0.mca")));
    }

    @Test
    void missingWorldIsAnError() {
        assertThatThrownBy(() -> WorldArchiver.archive(tmp, "world", tmp.resolve("x.tar.gz")))
                .isInstanceOf(IOException.class).hasMessageContaining("World directory not found");
    }

    @Test
    void refusesToExtractIntoAnExistingDirectory() throws IOException {
        Path data = tmp.resolve("data");
        WorldFixtures.world(data);
        Path archive = tmp.resolve("w.tar.gz");
        WorldArchiver.archive(data, "world", archive);
        Files.createDirectories(tmp.resolve("exists"));

        assertThatThrownBy(() -> WorldArchiver.extract(archive, tmp.resolve("exists"))).isInstanceOf(IOException.class);
    }

    @Test
    void rejectsPathTraversal() throws IOException {
        Path evil = tmp.resolve("evil.tar.gz");
        try (OutputStream o = Files.newOutputStream(evil);
             GzipCompressorOutputStream gz = new GzipCompressorOutputStream(o);
             TarArchiveOutputStream tar = new TarArchiveOutputStream(gz)) {
            TarArchiveEntry e = new TarArchiveEntry("world/../../escape.txt");
            byte[] data = "pwned".getBytes();
            e.setSize(data.length);
            tar.putArchiveEntry(e);
            tar.write(data);
            tar.closeArchiveEntry();
        }

        assertThatThrownBy(() -> WorldArchiver.extract(evil, tmp.resolve("out"))).hasMessageContaining("Unsafe path");
        assertThat(tmp.resolve("escape.txt")).doesNotExist();
    }

    @Test
    void rejectsSymlinks() throws IOException {
        Path evil = tmp.resolve("link.tar.gz");
        try (OutputStream o = Files.newOutputStream(evil);
             GzipCompressorOutputStream gz = new GzipCompressorOutputStream(o);
             TarArchiveOutputStream tar = new TarArchiveOutputStream(gz)) {
            TarArchiveEntry e = new TarArchiveEntry("world/link", TarArchiveEntry.LF_SYMLINK);
            e.setLinkName("/etc/passwd");
            tar.putArchiveEntry(e);
            tar.closeArchiveEntry();
        }

        assertThatThrownBy(() -> WorldArchiver.extract(evil, tmp.resolve("out"))).hasMessageContaining("Unsupported entry");
    }

    @Test
    void deleteTreeRemovesEverythingAndToleratesMissingDirs() throws IOException {
        Path w = WorldFixtures.world(tmp.resolve("d"));
        WorldArchiver.deleteTree(w);
        WorldArchiver.deleteTree(w);
        assertThat(w).doesNotExist();
    }
}
