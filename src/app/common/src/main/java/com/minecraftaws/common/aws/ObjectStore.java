package com.minecraftaws.common.aws;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The subset of S3 the app uses, behind an interface so tests can use an in-memory store. */
public interface ObjectStore {

    /** One object in a listing. */
    record Summary(String key, long size, Instant lastModified) {}

    /** Thrown when a key does not exist. */
    final class NotFoundException extends IOException {
        private static final long serialVersionUID = 1L;

        public NotFoundException(String key) {
            super("No such object: " + key);
        }
    }

    /** Uploads a local file with user metadata (x-amz-meta-*) and object tags. */
    void putFile(String key, Path file, Map<String, String> metadata, Map<String, String> tags) throws IOException;

    void putBytes(String key, byte[] data, String contentType) throws IOException;

    Optional<byte[]> getBytes(String key) throws IOException;

    /** Downloads to {@code dest} (replacing it) and returns the object's user metadata. */
    Map<String, String> download(String key, Path dest) throws IOException;

    /** User metadata of an object. */
    Map<String, String> metadata(String key) throws IOException;

    /** All objects under a prefix (recursively), in key order. */
    List<Summary> list(String prefix) throws IOException;

    /** Server-side copy; keeps metadata, replaces tags with {@code tags}. */
    void copy(String sourceKey, String destinationKey, Map<String, String> tags) throws IOException;

    void delete(List<String> keys) throws IOException;
}
