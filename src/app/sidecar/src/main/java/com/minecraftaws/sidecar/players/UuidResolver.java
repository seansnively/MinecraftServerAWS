package com.minecraftaws.sidecar.players;

import com.fasterxml.jackson.core.type.TypeReference;
import com.minecraftaws.common.aws.ObjectStore;
import com.minecraftaws.common.json.Json;
import com.minecraftaws.common.mojang.MojangApi;
import com.minecraftaws.common.mojang.MojangApi.Profile;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Username → Java profile (UUID), cached in {@code worlds/<server>/_meta/uuids.json} so starts don't depend on
 * the Mojang API (which rate-limits). Unknown names are skipped with a warning; they can't join until fixed.
 */
public final class UuidResolver {

    private static final Logger LOG = LoggerFactory.getLogger(UuidResolver.class);

    private final ObjectStore store;
    private final String cacheKey;
    private final MojangApi mojang;

    public UuidResolver(ObjectStore store, String serverName, MojangApi mojang) {
        this.store = store;
        this.cacheKey = "worlds/" + serverName + "/_meta/uuids.json";
        this.mojang = mojang;
    }

    public List<Profile> resolve(List<String> names) throws IOException {
        Map<String, Profile> cache = load();
        boolean changed = false;
        List<Profile> out = new ArrayList<>();
        for (String name : names) {
            String k = name.toLowerCase(Locale.ROOT);
            Profile p = cache.get(k);
            if (p == null) {
                Optional<Profile> found;
                try {
                    found = mojang.profile(name);
                } catch (IOException e) {
                    LOG.warn("Could not look up {} with Mojang ({}); skipping for now", name, e.getMessage());
                    continue;
                }
                if (found.isEmpty()) {
                    LOG.warn("'{}' is not a Minecraft Java Edition account; skipping", name);
                    continue;
                }
                p = found.get();
                cache.put(k, p);
                changed = true;
            }
            out.add(p);
        }
        if (changed) {
            store.putBytes(cacheKey, Json.write(cache), "application/json");
        }
        return out;
    }

    private Map<String, Profile> load() throws IOException {
        Optional<byte[]> raw = store.getBytes(cacheKey);
        if (raw.isEmpty()) {
            return new TreeMap<>();
        }
        try {
            return new TreeMap<>(Json.MAPPER.readValue(raw.get(), new TypeReference<Map<String, Profile>>() {}));
        } catch (IOException e) {
            LOG.warn("Ignoring unreadable UUID cache {}: {}", cacheKey, e.getMessage());
            return new TreeMap<>();
        }
    }
}
