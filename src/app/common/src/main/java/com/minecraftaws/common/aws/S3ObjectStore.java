package com.minecraftaws.common.aws;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ChecksumMode;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.MetadataDirective;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.TaggingDirective;

/** {@link ObjectStore} backed by one S3 bucket. Single PUTs (snapshots are well under the 5 GB limit). */
public final class S3ObjectStore implements ObjectStore {

    private final S3Client s3;
    private final String bucket;

    public S3ObjectStore(S3Client s3, String bucket) {
        this.s3 = s3;
        this.bucket = bucket;
    }

    static String tagging(Map<String, String> tags) {
        return tags.entrySet().stream()
                .map(e -> urlEncode(e.getKey()) + "=" + urlEncode(e.getValue()))
                .collect(Collectors.joining("&"));
    }

    private static String urlEncode(String s) {
        return java.net.URLEncoder.encode(s, java.nio.charset.StandardCharsets.UTF_8);
    }

    @Override
    public void putFile(String key, Path file, Map<String, String> metadata, Map<String, String> tags) {
        s3.putObject(PutObjectRequest.builder().bucket(bucket).key(key).metadata(metadata).tagging(tagging(tags))
                .contentType("application/gzip").build(), RequestBody.fromFile(file));
    }

    @Override
    public void putBytes(String key, byte[] data, String contentType) {
        s3.putObject(PutObjectRequest.builder().bucket(bucket).key(key).contentType(contentType).build(),
                RequestBody.fromBytes(data));
    }

    @Override
    public Optional<byte[]> getBytes(String key) {
        try {
            ResponseBytes<GetObjectResponse> bytes = s3.getObject(
                    GetObjectRequest.builder().bucket(bucket).key(key).build(), ResponseTransformer.toBytes());
            return Optional.of(bytes.asByteArray());
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        }
    }

    @Override
    public Map<String, String> download(String key, Path dest) throws IOException {
        Path tmp = dest.resolveSibling(dest.getFileName() + ".part");
        try {
            // ChecksumMode.ENABLED: the SDK verifies the stored checksum after reading the whole body.
            GetObjectResponse r = s3.getObject(GetObjectRequest.builder().bucket(bucket).key(key)
                    .checksumMode(ChecksumMode.ENABLED).build(), ResponseTransformer.toFile(tmp));
            Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return r.metadata();
        } catch (NoSuchKeyException e) {
            throw new NotFoundException(key);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @Override
    public Map<String, String> metadata(String key) throws IOException {
        try {
            return s3.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build()).metadata();
        } catch (NoSuchKeyException e) {
            throw new NotFoundException(key);
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                throw new NotFoundException(key);
            }
            throw e;
        }
    }

    @Override
    public List<Summary> list(String prefix) {
        List<Summary> out = new ArrayList<>();
        String token = null;
        do {
            ListObjectsV2Response page = s3.listObjectsV2(ListObjectsV2Request.builder()
                    .bucket(bucket).prefix(prefix).continuationToken(token).build());
            page.contents().forEach(o -> out.add(new Summary(o.key(), o.size(), o.lastModified())));
            token = page.isTruncated() ? page.nextContinuationToken() : null;
        } while (token != null);
        return out;
    }

    @Override
    public void copy(String sourceKey, String destinationKey, Map<String, String> tags) {
        s3.copyObject(CopyObjectRequest.builder()
                .sourceBucket(bucket).sourceKey(sourceKey)
                .destinationBucket(bucket).destinationKey(destinationKey)
                .metadataDirective(MetadataDirective.COPY)
                .taggingDirective(TaggingDirective.REPLACE).tagging(tagging(tags))
                .build());
    }

    @Override
    public void delete(List<String> keys) throws IOException {
        for (int i = 0; i < keys.size(); i += 1000) {
            List<ObjectIdentifier> batch = keys.subList(i, Math.min(keys.size(), i + 1000)).stream()
                    .map(k -> ObjectIdentifier.builder().key(k).build()).toList();
            DeleteObjectsResponse r = s3.deleteObjects(DeleteObjectsRequest.builder().bucket(bucket)
                    .delete(Delete.builder().objects(batch).quiet(true).build()).build());
            if (r.hasErrors() && !r.errors().isEmpty()) {
                throw new IOException("Failed to delete " + r.errors().size() + " objects, first: "
                        + r.errors().get(0).key() + " (" + r.errors().get(0).message() + ")");
            }
        }
    }
}
