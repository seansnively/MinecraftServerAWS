package com.minecraftaws.common.snapshot;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Identifies one world on a server: {@code <name>-<version it was created on>}, e.g. {@code main-26.3}.
 *
 * <p>The version suffix is added automatically when a world is created, so the id always shows which
 * Minecraft version the world started on. (Each snapshot key separately records the version it was
 * saved with.)
 */
public record WorldId(String name, String createdVersion) {

    /** Lowercase letters, digits and hyphens; starts with a letter; at most 24 characters. */
    static final String NAME_REGEX = "[a-z][a-z0-9-]{0,23}";
    /** Release ids like {@code 26.3}, {@code 1.21.4}, plus pre-release / rc / snapshot suffixes. */
    static final String VERSION_REGEX = "\\d+\\.\\d+(?:\\.\\d+)?(?:-[a-z]+(?:-?\\d+)?)?";

    /** Full id pattern without capturing groups (safe to embed in other patterns). */
    public static final Pattern PATTERN = Pattern.compile(NAME_REGEX + "-" + VERSION_REGEX);

    private static final Pattern NAME = Pattern.compile(NAME_REGEX);
    private static final Pattern VERSION = Pattern.compile(VERSION_REGEX);
    // Reluctant name so the version suffix is the shortest valid tail ("my-world-2-26.3" -> "my-world-2", "26.3").
    private static final Pattern PARSE = Pattern.compile("^(" + NAME_REGEX + "?)-(" + VERSION_REGEX + ")$");

    public WorldId {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(createdVersion, "createdVersion");
        if (!NAME.matcher(name).matches() || name.endsWith("-")) {
            throw new IllegalArgumentException(
                    "World name '" + name + "' must be 1-24 lowercase letters, digits or hyphens, starting with a letter");
        }
        if (!VERSION.matcher(createdVersion).matches()) {
            throw new IllegalArgumentException("Unsupported Minecraft version for a world id: " + createdVersion);
        }
    }

    /** Parses {@code <name>-<version>}. */
    public static WorldId parse(String id) {
        Matcher m = PARSE.matcher(Objects.requireNonNull(id, "id"));
        if (!m.matches()) {
            throw new IllegalArgumentException("Not a world id (expected <name>-<version>, e.g. main-26.3): " + id);
        }
        return new WorldId(m.group(1), m.group(2));
    }

    @Override
    public String toString() {
        return name + "-" + createdVersion;
    }
}
