package com.minecraftaws.common.fakes;

import com.minecraftaws.common.aws.Parameters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** {@link Parameters} in memory, recording writes. */
public final class InMemoryParameters implements Parameters {

    public final Map<String, String> values = new ConcurrentHashMap<>();
    public final List<String> writes = new ArrayList<>();

    public InMemoryParameters with(String name, String value) {
        values.put(name, value);
        return this;
    }

    /** Typical seeded state of a fresh deploy. */
    public static InMemoryParameters defaults() {
        return new InMemoryParameters()
                .with(WHITELIST, "Alice,Bob")
                .with(OPS, "Alice")
                .with(VERSION, "26.3")
                .with(HOLD_VERSION, "false")
                .with(RESTORE_KEY, LATEST)
                .with(ACTIVE_WORLD, "main-26.3")
                .with(SNAPSHOT_REQUEST, NONE);
    }

    @Override
    public Optional<String> find(String name) {
        return Optional.ofNullable(values.get(name));
    }

    @Override
    public synchronized void put(String name, String value) {
        values.put(name, value);
        writes.add(name + "=" + value);
    }
}
