package com.minecraftaws.sidecar;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Entry point for the Java container image. The ECS task definition picks the mode via the command:
 *
 * <ul>
 *   <li>{@code restore}: init container; pulls the latest (or requested) snapshot into /data, then exits 0.
 *   <li>{@code backup}: long-running sidecar; 15-minute snapshots, metrics, final snapshot on SIGTERM.
 *   <li>{@code update}: pre-open Fargate task; Mojang version check, pre-update backup, bump SSM version.
 * </ul>
 */
public final class Main {

    private static final Logger LOG = LoggerFactory.getLogger(Main.class);

    /** Exit code for bad command-line usage (sysexits EX_USAGE). */
    static final int EXIT_USAGE = 64;

    public enum Mode {
        RESTORE, BACKUP, UPDATE;

        static Optional<Mode> parse(String arg) {
            return Arrays.stream(values())
                    .filter(m -> m.name().equals(arg.toUpperCase(Locale.ROOT)))
                    .findFirst();
        }
    }

    private Main() {}

    public static void main(String[] args) {
        System.exit(run(args));
    }

    static int run(String[] args) {
        if (args.length != 1) {
            LOG.error("Usage: sidecar <restore|backup|update>");
            return EXIT_USAGE;
        }
        Optional<Mode> mode = Mode.parse(args[0]);
        if (mode.isEmpty()) {
            LOG.error("Unknown mode '{}'. Expected one of {}", args[0], Arrays.toString(Mode.values()));
            return EXIT_USAGE;
        }
        LOG.info("Starting in {} mode", mode.get());
        return switch (mode.get()) {
            // Implemented in Phase 4 (see claude/notes/TASKS.md 4.2–4.7).
            case RESTORE, BACKUP, UPDATE -> {
                LOG.error("{} mode is not implemented yet", mode.get());
                yield 1;
            }
        };
    }
}
