package com.minecraftaws.common.fakes;

import com.minecraftaws.common.mojang.MojangApi;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Mojang API stand-in: deterministic UUIDs per name; configurable latest release. */
public final class FakeMojang implements MojangApi {

    public String latest = "26.3";
    public int javaMajor = 25;
    public final List<String> lookups = new ArrayList<>();
    public final Map<String, Optional<Profile>> overrides = new HashMap<>();
    public boolean down;

    public static String uuidFor(String name) {
        return UUID.nameUUIDFromBytes(name.toLowerCase(java.util.Locale.ROOT).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    @Override
    public Release latestRelease() throws IOException {
        if (down) {
            throw new IOException("Mojang is down");
        }
        return new Release(latest, "https://example.invalid/" + latest + ".json", "");
    }

    @Override
    public int requiredJavaMajor(Release release) {
        return javaMajor;
    }

    @Override
    public Optional<Profile> profile(String username) throws IOException {
        lookups.add(username);
        if (down) {
            throw new IOException("Mojang is down");
        }
        return overrides.getOrDefault(username, Optional.of(new Profile(uuidFor(username), username)));
    }
}
