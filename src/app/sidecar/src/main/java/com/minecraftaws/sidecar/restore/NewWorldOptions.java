package com.minecraftaws.sidecar.restore;

import com.minecraftaws.common.snapshot.WorldId;
import com.minecraftaws.common.snapshot.WorldMetadata;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** Game mode and seed chosen with {@code mc world new}; ignored unless they were chosen for this very world. */
public record NewWorldOptions(String gameMode, String seed) {

    private static final Set<String> MODES = Set.of("survival", "creative");
    /** Conservative: goes into server.properties, so no newlines, backslashes or other escapes. */
    private static final Pattern SEED = Pattern.compile("[A-Za-z0-9 _.+-]{1,64}");
    private static final NewWorldOptions DEFAULT = new NewWorldOptions(WorldMetadata.DEFAULT_GAME_MODE, null);

    public static NewWorldOptions parse(Optional<String> value, WorldId world) {
        String[] parts = value.orElse("").split("\\|", 3);
        if (parts.length != 3 || !parts[0].equals(world.toString())) {
            return DEFAULT;
        }
        if (!MODES.contains(parts[1]) || !(parts[2].isEmpty() || SEED.matcher(parts[2]).matches())) {
            throw new IllegalArgumentException("Invalid new-world setting: " + value.orElse(""));
        }
        return new NewWorldOptions(parts[1], parts[2].isEmpty() ? null : parts[2]);
    }
}
