package com.minecraftaws.common.fakes;

import com.minecraftaws.common.aws.ObjectStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/** {@link ObjectStore} in memory, recording metadata and tags. */
public final class InMemoryObjectStore implements ObjectStore {

    public record Obj(byte[] data, Map<String, String> metadata, Map<String, String> tags, Instant lastModified) {}

    public final TreeMap<String, Obj> objects = new TreeMap<>();
    /** When true, the next putFile records a wrong checksum (simulates an upload that didn't land intact). */
    public boolean corruptNextUpload;

    @Override
    public synchronized void putFile(String key, Path file, Map<String, String> metadata, Map<String, String> tags) throws IOException {
        byte[] data = Files.readAllBytes(file);
        Map<String, String> meta = new java.util.HashMap<>(metadata);
        if (corruptNextUpload) {
            meta.put("sha256", "0".repeat(64));
            corruptNextUpload = false;
        }
        objects.put(key, new Obj(data, Map.copyOf(meta), Map.copyOf(tags), Instant.now()));
    }

    @Override
    public synchronized void putBytes(String key, byte[] data, String contentType) {
        objects.put(key, new Obj(data.clone(), Map.of(), Map.of(), Instant.now()));
    }

    @Override
    public synchronized Optional<byte[]> getBytes(String key) {
        return Optional.ofNullable(objects.get(key)).map(o -> o.data().clone());
    }

    @Override
    public synchronized Map<String, String> download(String key, Path dest) throws IOException {
        Obj o = objects.get(key);
        if (o == null) {
            throw new NotFoundException(key);
        }
        Files.write(dest, o.data());
        return o.metadata();
    }

    @Override
    public synchronized Map<String, String> metadata(String key) throws IOException {
        Obj o = objects.get(key);
        if (o == null) {
            throw new NotFoundException(key);
        }
        return o.metadata();
    }

    @Override
    public synchronized List<Summary> list(String prefix) {
        List<Summary> out = new ArrayList<>();
        objects.tailMap(prefix).forEach((k, o) -> {
            if (k.startsWith(prefix)) {
                out.add(new Summary(k, o.data().length, o.lastModified()));
            }
        });
        return out;
    }

    @Override
    public synchronized void copy(String sourceKey, String destinationKey, Map<String, String> tags) throws IOException {
        Obj o = objects.get(sourceKey);
        if (o == null) {
            throw new NotFoundException(sourceKey);
        }
        objects.put(destinationKey, new Obj(o.data(), o.metadata(), Map.copyOf(tags), Instant.now()));
    }

    @Override
    public synchronized void delete(List<String> keys) {
        keys.forEach(objects::remove);
    }

    public synchronized List<String> keys(String prefix) {
        return list(prefix).stream().map(Summary::key).toList();
    }
}
