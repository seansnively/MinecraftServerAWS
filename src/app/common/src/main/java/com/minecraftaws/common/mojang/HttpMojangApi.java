package com.minecraftaws.common.mojang;

import com.fasterxml.jackson.databind.JsonNode;
import com.minecraftaws.common.json.Json;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;

/** {@link MojangApi} over HTTPS (java.net.http). */
public final class HttpMojangApi implements MojangApi {

    public static final URI MANIFEST = URI.create("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");
    static final String PROFILE_URL = "https://api.mojang.com/users/profiles/minecraft/";
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_]{3,16}");

    private final HttpClient http;
    private final URI manifest;
    private final String profileUrl;

    public HttpMojangApi() {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build(),
                MANIFEST, PROFILE_URL);
    }

    HttpMojangApi(HttpClient http, URI manifest, String profileUrl) {
        this.http = http;
        this.manifest = manifest;
        this.profileUrl = profileUrl;
    }

    @Override
    public Release latestRelease() throws IOException {
        JsonNode root = Json.MAPPER.readTree(get(manifest).body());
        String id = root.path("latest").path("release").asText("");
        for (JsonNode v : root.path("versions")) {
            if (id.equals(v.path("id").asText())) {
                return new Release(id, v.path("url").asText(), v.path("sha1").asText());
            }
        }
        throw new IOException("Latest release '" + id + "' not found in the Mojang version manifest");
    }

    @Override
    public int requiredJavaMajor(Release release) throws IOException {
        byte[] body = get(URI.create(release.url())).body();
        if (!release.sha1().isEmpty() && !release.sha1().equalsIgnoreCase(sha1(body))) {
            throw new IOException("Version JSON for " + release.id() + " failed its SHA-1 check");
        }
        int major = Json.MAPPER.readTree(body).path("javaVersion").path("majorVersion").asInt(0);
        if (major <= 0) {
            throw new IOException("Version JSON for " + release.id() + " has no javaVersion.majorVersion");
        }
        return major;
    }

    @Override
    public Optional<Profile> profile(String username) throws IOException {
        if (!USERNAME.matcher(username).matches()) {
            return Optional.empty();
        }
        HttpResponse<byte[]> r = send(URI.create(profileUrl + username));
        if (r.statusCode() == 404 || r.statusCode() == 204) {
            return Optional.empty();
        }
        if (r.statusCode() != 200) {
            throw new IOException("Mojang profile lookup for " + username + " returned HTTP " + r.statusCode());
        }
        JsonNode p = Json.MAPPER.readTree(r.body());
        return Optional.of(new Profile(dashed(p.path("id").asText()), p.path("name").asText(username)));
    }

    /** 32-hex Mojang id → standard dashed UUID (the form whitelist.json uses). */
    static String dashed(String hex) {
        if (hex.length() != 32) {
            return hex;
        }
        return hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-" + hex.substring(12, 16) + "-"
                + hex.substring(16, 20) + "-" + hex.substring(20);
    }

    private HttpResponse<byte[]> get(URI uri) throws IOException {
        HttpResponse<byte[]> r = send(uri);
        if (r.statusCode() != 200) {
            throw new IOException("GET " + uri + " returned HTTP " + r.statusCode());
        }
        return r;
    }

    private HttpResponse<byte[]> send(URI uri) throws IOException {
        try {
            return http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20)).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted calling " + uri, e);
        }
    }

    private static String sha1(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
