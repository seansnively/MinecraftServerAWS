package com.minecraftaws.sidecar.players;

import com.minecraftaws.common.json.Json;
import com.minecraftaws.common.mojang.MojangApi.Profile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Writes {@code whitelist.json} and {@code ops.json} into /data before the server starts. The itzg image
 * leaves them untouched because WHITELIST/OPS env vars are not set; ENFORCE_WHITELIST makes them binding.
 */
public final class PlayerFiles {

    /** Operator permission level 4 = all commands. */
    static final int OP_LEVEL = 4;

    private PlayerFiles() {}

    public static void write(Path dataDir, List<Profile> whitelist, List<Profile> ops) throws IOException {
        List<Map<String, Object>> wl = whitelist.stream().map(p -> entry(p)).toList();
        List<Map<String, Object>> op = ops.stream().map(p -> {
            Map<String, Object> m = entry(p);
            m.put("level", OP_LEVEL);
            m.put("bypassesPlayerLimit", false);
            return m;
        }).toList();
        atomicWrite(dataDir.resolve("whitelist.json"), Json.write(wl));
        atomicWrite(dataDir.resolve("ops.json"), Json.write(op));
    }

    private static Map<String, Object> entry(Profile p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("uuid", p.uuid());
        m.put("name", p.name());
        return m;
    }

    private static void atomicWrite(Path target, byte[] data) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.write(tmp, data);
        Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }
}
