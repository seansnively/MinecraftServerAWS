package com.minecraftaws.common.aws;

import java.util.Optional;

/** Runtime settings in SSM Parameter Store under {@code /minecraft/<server>/}; names are relative (e.g. "version"). */
public interface Parameters {

    String SCHEDULE = "schedule";
    String WHITELIST = "whitelist";
    String OPS = "ops";
    String VERSION = "version";
    String HOLD_VERSION = "hold-version";
    String RESTORE_KEY = "restore-key";
    String ACTIVE_WORLD = "active-world";
    String SNAPSHOT_REQUEST = "snapshot-request";
    /** {@code none}, or {@code <world-id>|<survival|creative>|<seed or empty>} written by {@code mc world new}. */
    String NEW_WORLD = "new-world";

    /** Value meaning "no pending request" for one-shot parameters. */
    String NONE = "none";
    /** Value of restore-key meaning "the newest verified snapshot". */
    String LATEST = "latest";

    Optional<String> find(String name);

    default String get(String name) {
        return find(name).orElseThrow(() -> new IllegalStateException("Missing SSM parameter: " + name));
    }

    void put(String name, String value);
}
