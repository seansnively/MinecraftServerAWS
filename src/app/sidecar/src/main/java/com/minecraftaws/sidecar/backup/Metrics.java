package com.minecraftaws.sidecar.backup;

import com.minecraftaws.common.json.Json;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * CloudWatch custom metrics via the Embedded Metric Format: one JSON line on stdout, which the awslogs driver
 * ships to CloudWatch Logs, where it becomes metrics automatically (no PutMetricData calls or permissions).
 * Namespace {@code Minecraft}, dimension {@code Server}.
 */
public final class Metrics {

    public static final String NAMESPACE = "Minecraft";

    private final String serverName;
    private final PrintStream out;
    private final Clock clock;

    public Metrics(String serverName, PrintStream out, Clock clock) {
        this.serverName = serverName;
        this.out = out;
        this.clock = clock;
    }

    /** Emits the given metrics (name → value) in one EMF record. Units: Count unless the name ends in Ms/Seconds. */
    public void emit(Map<String, Number> values) {
        List<Map<String, String>> defs = values.keySet().stream().map(n -> Map.of("Name", n, "Unit", unit(n))).toList();
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("_aws", Map.of(
                "Timestamp", clock.millis(),
                "CloudWatchMetrics", List.of(Map.of(
                        "Namespace", NAMESPACE,
                        "Dimensions", List.of(List.of("Server")),
                        "Metrics", defs))));
        record.put("Server", serverName);
        record.putAll(values);
        String line;
        try {
            line = Json.MAPPER.writer().without(com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT)
                    .writeValueAsString(record);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        synchronized (out) {
            out.write(bytes, 0, bytes.length);
            out.flush();
        }
    }

    private static String unit(String name) {
        if (name.endsWith("Ms")) {
            return "Milliseconds";
        }
        if (name.endsWith("Seconds")) {
            return "Seconds";
        }
        return "Count";
    }
}
