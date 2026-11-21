package com.minecraftaws.lambdas.schedule;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Parsed, validated form of the operator's schedule YAML (see {@code src/CDK/config/schedule.yaml}).
 *
 * @param timezone            IANA zone all times are in (America/New_York)
 * @param startEarlyMinutes   the server is started this long before each open time
 * @param updateCheckMinutes  the updater (version check + pre-update backup) runs this long before open
 * @param weekly              recurring windows by weekday
 * @param oneOff              extra sessions on specific dates
 * @param skip                dates whose weekly windows are cancelled
 */
public record ScheduleConfig(
        ZoneId timezone,
        int startEarlyMinutes,
        int updateCheckMinutes,
        Map<DayOfWeek, List<Window>> weekly,
        List<OneOff> oneOff,
        Set<LocalDate> skip) {

    public static final int DEFAULT_START_EARLY_MINUTES = 10;
    public static final int DEFAULT_UPDATE_CHECK_MINUTES = 20;

    public ScheduleConfig {
        weekly = Map.copyOf(weekly);
        oneOff = List.copyOf(oneOff);
        skip = Set.copyOf(skip);
    }

    /**
     * An open/close pair in local time. A close at or before the open means the window ends the next day
     * (e.g. {@code 20:00-01:00}).
     */
    public record Window(LocalTime open, LocalTime close) {
        public boolean crossesMidnight() {
            return !close.isAfter(open);
        }

        /** Length in minutes, accounting for midnight crossing. */
        public long minutes() {
            long m = java.time.Duration.between(open, close).toMinutes();
            return crossesMidnight() ? m + 24 * 60 : m;
        }

        @Override
        public String toString() {
            return open + "-" + close;
        }
    }

    /** A one-time session on a specific date. */
    public record OneOff(LocalDate date, Window window) {}
}
