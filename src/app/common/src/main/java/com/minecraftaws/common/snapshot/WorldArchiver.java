package com.minecraftaws.common.snapshot;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.Deflater;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipParameters;

/**
 * tar.gz of one world directory (entries are {@code world/...}), with a SHA-256 of the archive.
 *
 * <p>Small files (player data, level.dat, advancements) are read fully into memory before their entry is
 * written: Minecraft may still write them while saving is off, and a tar entry's size must not change mid-copy.
 */
public final class WorldArchiver {

    /** Files at or below this size are buffered in memory (see class comment). */
    static final long BUFFER_LIMIT = 4L * 1024 * 1024;
    /** Region files are already zlib-compressed; a fast level loses little and saves CPU. */
    static final int GZIP_LEVEL = Deflater.BEST_SPEED;

    public record Result(String sha256, long compressedBytes, long uncompressedBytes, int files) {}

    private WorldArchiver() {}

    public static Result archive(Path dataDir, String worldDirName, Path outFile) throws IOException {
        Path world = dataDir.resolve(worldDirName);
        if (!Files.isDirectory(world)) {
            throw new IOException("World directory not found: " + world);
        }
        MessageDigest sha = sha256();
        long[] uncompressed = {0};
        int[] files = {0};
        GzipParameters gz = new GzipParameters();
        gz.setCompressionLevel(GZIP_LEVEL);
        try (OutputStream file = new BufferedOutputStream(Files.newOutputStream(outFile), 1 << 20);
             DigestOutputStream digest = new DigestOutputStream(file, sha);
             GzipCompressorOutputStream gzip = new GzipCompressorOutputStream(digest, gz);
             TarArchiveOutputStream tar = new TarArchiveOutputStream(gzip)) {
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);
            Files.walkFileTree(world, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    TarArchiveEntry e = new TarArchiveEntry(dir.toFile(), entryName(dataDir, dir) + "/");
                    tar.putArchiveEntry(e);
                    tar.closeArchiveEntry();
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) throws IOException {
                    if (!attrs.isRegularFile() || f.getFileName().toString().equals("session.lock")) {
                        return FileVisitResult.CONTINUE; // the lock is held by the running server
                    }
                    String name = entryName(dataDir, f);
                    if (attrs.size() <= BUFFER_LIMIT) {
                        byte[] data = Files.readAllBytes(f);
                        TarArchiveEntry e = new TarArchiveEntry(name);
                        e.setSize(data.length);
                        e.setModTime(attrs.lastModifiedTime());
                        tar.putArchiveEntry(e);
                        tar.write(data);
                        uncompressed[0] += data.length;
                    } else {
                        TarArchiveEntry e = new TarArchiveEntry(f.toFile(), name);
                        tar.putArchiveEntry(e);
                        try (InputStream in = Files.newInputStream(f)) {
                            uncompressed[0] += in.transferTo(tar);
                        }
                    }
                    tar.closeArchiveEntry();
                    files[0]++;
                    return FileVisitResult.CONTINUE;
                }
            });
            tar.finish();
        }
        return new Result(HexFormat.of().formatHex(sha.digest()), Files.size(outFile), uncompressed[0], files[0]);
    }

    /** SHA-256 (hex) of a file. */
    public static String sha256(Path file) throws IOException {
        MessageDigest sha = sha256();
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file), 1 << 20)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                sha.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(sha.digest());
    }

    /**
     * Extracts an archive produced by {@link #archive} into {@code destDir}, which must not exist yet.
     * Rejects absolute paths, {@code ..} segments and links, so a tampered archive cannot write outside destDir.
     *
     * @return number of regular files extracted
     */
    public static int extract(Path archive, Path destDir) throws IOException {
        if (Files.exists(destDir)) {
            throw new IOException("Extraction target already exists: " + destDir);
        }
        Files.createDirectories(destDir);
        Path root = destDir.toRealPath();
        int files = 0;
        try (InputStream in = new BufferedInputStream(Files.newInputStream(archive), 1 << 20);
             GzipCompressorInputStream gz = new GzipCompressorInputStream(in);
             TarArchiveInputStream tar = new TarArchiveInputStream(gz)) {
            TarArchiveEntry e;
            while ((e = tar.getNextEntry()) != null) {
                String name = e.getName();
                if (name.startsWith("/") || name.contains("\\") || List.of(name.split("/")).contains("..")) {
                    throw new IOException("Unsafe path in archive: " + name);
                }
                if (e.isSymbolicLink() || e.isLink() || !(e.isDirectory() || e.isFile())) {
                    throw new IOException("Unsupported entry type in archive: " + name);
                }
                Path target = root.resolve(name).normalize();
                if (!target.startsWith(root)) {
                    throw new IOException("Unsafe path in archive: " + name);
                }
                if (e.isDirectory()) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(tar, target, StandardCopyOption.REPLACE_EXISTING);
                    Files.setLastModifiedTime(target, e.getLastModifiedTime());
                    files++;
                }
            }
        }
        return files;
    }

    /** Recursively deletes a directory if it exists (no symlink following). */
    public static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        List<Path> paths = new ArrayList<>();
        try (var s = Files.walk(dir)) {
            s.forEach(paths::add);
        }
        for (int i = paths.size() - 1; i >= 0; i--) {
            Files.delete(paths.get(i));
        }
    }

    private static String entryName(Path dataDir, Path p) {
        return dataDir.relativize(p).toString().replace(java.io.File.separatorChar, '/');
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
