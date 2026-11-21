package com.minecraftaws.common.mojang;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Against a local HTTP server serving Mojang-shaped responses. */
class HttpMojangApiTest {

    private HttpServer http;
    private HttpMojangApi api;
    private String base;
    private String versionJson = "{\"id\":\"26.4\",\"javaVersion\":{\"component\":\"java-runtime-delta\",\"majorVersion\":25}}";

    @BeforeEach
    void start() throws Exception {
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = "http://127.0.0.1:" + http.getAddress().getPort();
        String sha1 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(versionJson.getBytes(StandardCharsets.UTF_8)));
        respond("/manifest", "{\"latest\":{\"release\":\"26.4\",\"snapshot\":\"26.5-snapshot-1\"},\"versions\":["
                + "{\"id\":\"26.5-snapshot-1\",\"url\":\"" + base + "/x.json\",\"sha1\":\"\",\"time\":\"2026-11-20T00:00:00+00:00\"},"
                + "{\"id\":\"26.4\",\"url\":\"" + base + "/26.4.json\",\"sha1\":\"" + sha1 + "\"}]}", 200);
        respond("/26.4.json", versionJson, 200);
        respond("/profiles/Alice", "{\"id\":\"069a79f444e94726a5befca90e38aaf5\",\"name\":\"Alice\"}", 200);
        respond("/profiles/Nobody", "", 404);
        http.start();
        api = new HttpMojangApi(HttpClient.newHttpClient(), URI.create(base + "/manifest"), base + "/profiles/");
    }

    private void respond(String path, String body, int status) {
        http.createContext(path, ex -> {
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
            if (b.length > 0) {
                ex.getResponseBody().write(b);
            }
            ex.close();
        });
    }

    @AfterEach
    void stop() {
        http.stop(0);
    }

    @Test
    void findsTheLatestReleaseNotTheSnapshot() throws IOException {
        MojangApi.Release r = api.latestRelease();
        assertThat(r.id()).isEqualTo("26.4");
        assertThat(api.requiredJavaMajor(r)).isEqualTo(25);
    }

    @Test
    void rejectsAVersionJsonWithAWrongSha1() {
        MojangApi.Release bad = new MojangApi.Release("26.4", base + "/26.4.json", "0000000000000000000000000000000000000000");
        assertThatThrownBy(() -> api.requiredJavaMajor(bad)).hasMessageContaining("SHA-1");
    }

    @Test
    void looksUpProfilesWithDashedUuids() throws IOException {
        assertThat(api.profile("Alice")).contains(new MojangApi.Profile("069a79f4-44e9-4726-a5be-fca90e38aaf5", "Alice"));
        assertThat(api.profile("Nobody")).isEmpty();
        assertThat(api.profile("bad name!")).isEmpty();
    }
}
