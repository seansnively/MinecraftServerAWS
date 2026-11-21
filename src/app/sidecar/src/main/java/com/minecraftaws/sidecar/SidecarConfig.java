package com.minecraftaws.sidecar;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/** Settings injected by the ECS task definition (see the CDK `sidecarEnvironment()`). */
public record SidecarConfig(
        String serverName,
        String bucket,
        String paramPrefix,
        String region,
        Path dataDir,
        String rconHost,
        int rconPort,
        Optional<String> rconPassword,
        Duration backupInterval,
        int keepAuto,
        Optional<String> clusterName,
        Optional<String> serviceName,
        Optional<String> alertTopicArn,
        String versionPolicy,
        int imageJavaVersion) {

    /** World directory name inside /data (itzg LEVEL). */
    public static final String WORLD_DIR = "world";

    public Path worldDir() {
        return dataDir.resolve(WORLD_DIR);
    }

    /** Records which world id is on local disk, so a reused instance never mixes worlds. */
    public Path worldMarker() {
        return dataDir.resolve(".world-id");
    }

    /** Scratch space for archives and restores (same filesystem as /data, so renames are atomic). */
    public Path workDir() {
        return dataDir.resolve(".mc-work");
    }

    public static SidecarConfig fromEnvironment(Map<String, String> env) {
        return new SidecarConfig(
                require(env, "SERVER_NAME"),
                require(env, "BUCKET"),
                require(env, "PARAM_PREFIX"),
                env.getOrDefault("AWS_REGION", "us-east-1"),
                Path.of(env.getOrDefault("DATA_DIR", "/data")),
                env.getOrDefault("RCON_HOST", "127.0.0.1"),
                Integer.parseInt(env.getOrDefault("RCON_PORT", "25575")),
                optional(env, "RCON_PASSWORD"),
                Duration.ofMinutes(Long.parseLong(env.getOrDefault("BACKUP_INTERVAL_MINUTES", "15"))),
                Integer.parseInt(env.getOrDefault("KEEP_AUTO", "4")),
                optional(env, "CLUSTER_NAME"),
                optional(env, "SERVICE_NAME"),
                optional(env, "ALERT_TOPIC_ARN"),
                env.getOrDefault("VERSION_POLICY", "auto"),
                Integer.parseInt(env.getOrDefault("IMAGE_JAVA_VERSION", "25")));
    }

    private static String require(Map<String, String> env, String key) {
        return optional(env, key).orElseThrow(() -> new IllegalStateException("Missing environment variable " + key));
    }

    private static Optional<String> optional(Map<String, String> env, String key) {
        String v = env.get(key);
        return v == null || v.isBlank() ? Optional.empty() : Optional.of(v);
    }
}
