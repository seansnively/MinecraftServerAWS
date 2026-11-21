package com.minecraftaws.lambdas.schedule;

import com.minecraftaws.lambdas.schedule.ScheduleConfig.OneOff;
import com.minecraftaws.lambdas.schedule.ScheduleConfig.Window;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Expands a {@link ScheduleConfig} into concrete, timezone-aware actions for a rolling horizon.
 *
 * <p>Concrete one-time actions (instead of recurring cron rules) make skips, one-offs, midnight-crossing
 * windows and daylight-saving transitions plain date arithmetic. The reconciler re-plans daily, so the
 * horizon only needs to outlast a few missed runs.
 */
public final class SessionPlanner {

    /** How far ahead concrete schedules are created. */
    public static final Duration DEFAULT_HORIZON = Duration.ofDays(21);
    /** Actions closer than this to "now" are not created (EventBridge rejects past one-time schedules). */
    static final Duration MIN_LEAD = Duration.ofMinutes(2);

    public enum Kind {
        /** Version check + pre-update backup (Fargate updater task). */
        UPDATE,
        /** Service desiredCount = 1. */
        START,
        /** Service desiredCount = 0. */
        STOP;

        String label() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** One session (open → close) in local time. */
    public record Session(ZonedDateTime open, ZonedDateTime close) {}

    /** One scheduled action. Its {@link #name()} is unique and deterministic, so reconciling is a set diff. */
    public record Action(Kind kind, ZonedDateTime at) {
        private static final DateTimeFormatter NAME_TIME = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmm");

        /** e.g. {@code start-20261127T1850} (local time, minute precision). */
        public String name() {
            return kind.label() + "-" + NAME_TIME.format(at);
        }
    }

    private SessionPlanner() {}

    /** Sessions whose open is in [from, from + horizon), in chronological order. */
    public static List<Session> sessions(ScheduleConfig config, Instant from, Duration horizon) {
        ZonedDateTime start = from.atZone(config.timezone());
        ZonedDateTime end = from.plus(horizon).atZone(config.timezone());
        List<Session> sessions = new ArrayList<>();

        // Start a day early so a window that opened yesterday evening still yields its close.
        for (LocalDate day = start.toLocalDate().minusDays(1); !day.isAfter(end.toLocalDate()); day = day.plusDays(1)) {
            if (config.skip().contains(day)) {
                continue;
            }
            for (Window w : config.weekly().getOrDefault(day.getDayOfWeek(), List.of())) {
                sessions.add(toSession(config, day, w));
            }
        }
        for (OneOff o : config.oneOff()) {
            sessions.add(toSession(config, o.date(), o.window()));
        }
        return sessions.stream()
                .filter(s -> s.close().isAfter(start) && s.open().isBefore(end))
                .sorted(Comparator.comparing(Session::open))
                .toList();
    }

    /**
     * Future actions for the sessions in the horizon. A session already in progress keeps its STOP
     * but gets no START/UPDATE: the planner never turns the server on just because it ran mid-window.
     *
     * @param includeUpdates false when the version policy is {@code pinned}
     */
    public static List<Action> actions(ScheduleConfig config, Instant now, Duration horizon, boolean includeUpdates) {
        ZonedDateTime earliest = now.plus(MIN_LEAD).atZone(config.timezone());
        List<Action> actions = new ArrayList<>();
        for (Session s : sessions(config, now, horizon)) {
            if (includeUpdates) {
                actions.add(new Action(Kind.UPDATE, s.open().minusMinutes(config.updateCheckMinutes())));
            }
            actions.add(new Action(Kind.START, s.open().minusMinutes(config.startEarlyMinutes())));
            actions.add(new Action(Kind.STOP, s.close()));
        }
        return actions.stream()
                .filter(a -> !a.at().isBefore(earliest))
                .sorted(Comparator.comparing(Action::at).thenComparing(Action::kind))
                .toList();
    }

    private static Session toSession(ScheduleConfig config, LocalDate day, Window w) {
        ZonedDateTime open = day.atTime(w.open()).atZone(config.timezone());
        LocalDate closeDay = w.crossesMidnight() ? day.plusDays(1) : day;
        ZonedDateTime close = closeDay.atTime(w.close()).atZone(config.timezone());
        return new Session(open, close);
    }
}
