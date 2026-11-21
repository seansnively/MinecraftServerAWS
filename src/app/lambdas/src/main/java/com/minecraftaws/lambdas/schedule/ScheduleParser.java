package com.minecraftaws.lambdas.schedule;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.minecraftaws.lambdas.schedule.ScheduleConfig.OneOff;
import com.minecraftaws.lambdas.schedule.ScheduleConfig.Window;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses and validates the operator's schedule YAML. This is the single schedule parser in the project:
 * the reconciler Lambda uses it, and {@code mc schedule check} calls the Lambda in validate mode.
 *
 * <p>Error messages are written for a non-technical reader and name the line's key, e.g.
 * {@code weekly.friday[0]: "7pm-11pm" is not HH:MM-HH:MM (use 24-hour time, e.g. 19:00-23:00)}.
 */
public final class ScheduleParser {

    static final Set<String> TOP_LEVEL_KEYS =
            Set.of("timezone", "start_early_minutes", "update_check_minutes", "weekly", "one_off", "skip");
    static final int MIN_WINDOW_MINUTES = 30;
    static final int MAX_WINDOW_MINUTES = 23 * 60;

    private static final Pattern WINDOW = Pattern.compile("^\\s*(\\d{2}):(\\d{2})\\s*-\\s*(\\d{2}):(\\d{2})\\s*$");
    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());

    private ScheduleParser() {}

    public static ScheduleConfig parse(String yaml) throws ScheduleValidationException {
        List<String> errors = new ArrayList<>();
        JsonNode root;
        try {
            root = YAML.readTree(yaml == null ? "" : yaml);
        } catch (JsonProcessingException e) {
            throw new ScheduleValidationException(List.of("not valid YAML: " + e.getOriginalMessage()));
        }
        if (root == null || root.isMissingNode() || !root.isObject()) {
            throw new ScheduleValidationException(List.of("the schedule must be a list of settings like 'timezone:' and 'weekly:'"));
        }

        for (Map.Entry<String, JsonNode> property : root.properties()) {
            String key = property.getKey();
            if (!TOP_LEVEL_KEYS.contains(key)) {
                errors.add("unknown setting '" + key + "' (allowed: " + String.join(", ", sorted(TOP_LEVEL_KEYS)) + ")");
            }
        }

        ZoneId zone = parseZone(root.path("timezone"), errors);
        int startEarly = parseMinutes(root, "start_early_minutes", ScheduleConfig.DEFAULT_START_EARLY_MINUTES, 0, 60, errors);
        int updateCheck = parseMinutes(root, "update_check_minutes", ScheduleConfig.DEFAULT_UPDATE_CHECK_MINUTES, 5, 120, errors);
        if (updateCheck <= startEarly) {
            errors.add("update_check_minutes (" + updateCheck + ") must be larger than start_early_minutes (" + startEarly
                    + ") so the update check finishes before the server starts");
        }

        Map<DayOfWeek, List<Window>> weekly = parseWeekly(root.path("weekly"), errors);
        List<OneOff> oneOff = parseOneOffs(root.path("one_off"), errors);
        Set<LocalDate> skip = parseSkips(root.path("skip"), errors);

        if (errors.isEmpty()) {
            ScheduleConfig config = new ScheduleConfig(zone, startEarly, updateCheck, weekly, oneOff, skip);
            validateTimes(config, errors);
            validateOverlaps(config, errors);
            if (errors.isEmpty()) {
                return config;
            }
        }
        throw new ScheduleValidationException(errors);
    }

    private static ZoneId parseZone(JsonNode node, List<String> errors) {
        if (node.isMissingNode() || node.isNull()) {
            errors.add("timezone is missing (use: timezone: America/New_York)");
            return ZoneId.of("America/New_York");
        }
        try {
            return ZoneId.of(node.asText());
        } catch (DateTimeException e) {
            errors.add("timezone '" + node.asText() + "' is not a known time zone (use America/New_York)");
            return ZoneId.of("America/New_York");
        }
    }

    private static int parseMinutes(JsonNode root, String key, int dflt, int min, int max, List<String> errors) {
        JsonNode node = root.path(key);
        if (node.isMissingNode() || node.isNull()) {
            return dflt;
        }
        if (!node.canConvertToInt() || !node.isIntegralNumber()) {
            errors.add(key + " must be a whole number of minutes");
            return dflt;
        }
        int value = node.asInt();
        if (value < min || value > max) {
            errors.add(key + " must be between " + min + " and " + max);
        }
        return value;
    }

    private static Map<DayOfWeek, List<Window>> parseWeekly(JsonNode node, List<String> errors) {
        Map<DayOfWeek, List<Window>> weekly = new EnumMap<>(DayOfWeek.class);
        if (node.isMissingNode() || node.isNull()) {
            return weekly;
        }
        if (!node.isObject()) {
            errors.add("weekly must list days, e.g.  friday: [\"19:00-23:00\"]");
            return weekly;
        }
        for (Map.Entry<String, JsonNode> day : node.properties()) {
            DayOfWeek dow;
            try {
                dow = DayOfWeek.valueOf(day.getKey().trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                errors.add("weekly." + day.getKey() + ": not a day of the week (use monday ... sunday)");
                continue;
            }
            JsonNode list = day.getValue();
            List<JsonNode> items = new ArrayList<>();
            if (list.isTextual()) {
                items.add(list);
            } else if (list.isArray()) {
                list.forEach(items::add);
            } else if (!list.isNull()) {
                errors.add("weekly." + day.getKey() + ": use a list of times, e.g. [\"19:00-23:00\"]");
                continue;
            }
            List<Window> windows = new ArrayList<>();
            for (int i = 0; i < items.size(); i++) {
                Window w = parseWindow(items.get(i), "weekly." + day.getKey() + "[" + i + "]", errors);
                if (w != null) {
                    windows.add(w);
                }
            }
            weekly.computeIfAbsent(dow, d -> new ArrayList<>()).addAll(windows);
        }
        return weekly;
    }

    private static List<OneOff> parseOneOffs(JsonNode node, List<String> errors) {
        List<OneOff> result = new ArrayList<>();
        if (node.isMissingNode() || node.isNull()) {
            return result;
        }
        if (!node.isArray()) {
            errors.add("one_off must be a list, e.g.  - { date: 2026-12-26, window: \"12:00-20:00\" }");
            return result;
        }
        for (int i = 0; i < node.size(); i++) {
            JsonNode item = node.get(i);
            String where = "one_off[" + i + "]";
            if (!item.isObject() || !item.has("date") || !item.has("window") || item.size() != 2) {
                errors.add(where + ": needs exactly 'date' and 'window', e.g. { date: 2026-12-26, window: \"12:00-20:00\" }");
                continue;
            }
            LocalDate date = parseDate(item.get("date"), where + ".date", errors);
            Window window = parseWindow(item.get("window"), where + ".window", errors);
            if (date != null && window != null) {
                result.add(new OneOff(date, window));
            }
        }
        return result;
    }

    private static Set<LocalDate> parseSkips(JsonNode node, List<String> errors) {
        Set<LocalDate> result = new HashSet<>();
        if (node.isMissingNode() || node.isNull()) {
            return result;
        }
        if (!node.isArray()) {
            errors.add("skip must be a list of dates, e.g.  - 2026-12-25");
            return result;
        }
        for (int i = 0; i < node.size(); i++) {
            LocalDate d = parseDate(node.get(i), "skip[" + i + "]", errors);
            if (d != null) {
                result.add(d);
            }
        }
        return result;
    }

    private static LocalDate parseDate(JsonNode node, String where, List<String> errors) {
        try {
            return LocalDate.parse(node.asText());
        } catch (DateTimeParseException e) {
            errors.add(where + ": '" + node.asText() + "' is not a date like 2026-12-25");
            return null;
        }
    }

    static Window parseWindow(JsonNode node, String where, List<String> errors) {
        String text = node.asText();
        Matcher m = WINDOW.matcher(text);
        if (!node.isTextual() || !m.matches()) {
            errors.add(where + ": \"" + text + "\" is not HH:MM-HH:MM (use 24-hour time in quotes, e.g. \"19:00-23:00\")");
            return null;
        }
        LocalTime open;
        LocalTime close;
        try {
            open = LocalTime.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
            close = LocalTime.of(Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4)));
        } catch (DateTimeException e) {
            errors.add(where + ": \"" + text + "\" has an impossible time (hours 00-23, minutes 00-59)");
            return null;
        }
        Window w = new Window(open, close);
        if (w.minutes() < MIN_WINDOW_MINUTES) {
            errors.add(where + ": \"" + text + "\" is shorter than " + MIN_WINDOW_MINUTES + " minutes");
        } else if (w.minutes() > MAX_WINDOW_MINUTES) {
            errors.add(where + ": \"" + text + "\" is longer than 23 hours");
        }
        return w;
    }

    /** No action (update, start, open, close) may fall between 02:00 and 02:59 local: DST can skip or repeat it. */
    private static void validateTimes(ScheduleConfig config, List<String> errors) {
        for (var entry : config.weekly().entrySet()) {
            for (Window w : entry.getValue()) {
                checkDstHour(w, config, "weekly." + entry.getKey().name().toLowerCase(Locale.ROOT) + " " + w, errors);
            }
        }
        for (OneOff o : config.oneOff()) {
            checkDstHour(o.window(), config, "one_off " + o.date() + " " + o.window(), errors);
        }
    }

    private static void checkDstHour(Window w, ScheduleConfig config, String where, List<String> errors) {
        List<LocalTime> times = List.of(
                w.open().minusMinutes(config.updateCheckMinutes()),
                w.open().minusMinutes(config.startEarlyMinutes()),
                w.open(),
                w.close());
        if (times.stream().anyMatch(t -> t.getHour() == 2)) {
            errors.add(where + ": the server would start, update or stop between 02:00 and 02:59. Daylight saving "
                    + "time can skip or repeat that hour, so pick a different time");
        }
    }

    /** Weekly windows (and one-offs) must not overlap each other, including across midnight and week boundaries. */
    private static void validateOverlaps(ScheduleConfig config, List<String> errors) {
        record Span(String label, long start, long end) {}
        final long week = 7L * 24 * 60;
        List<Span> spans = new ArrayList<>();
        for (var entry : config.weekly().entrySet()) {
            long dayStart = (entry.getKey().getValue() - 1L) * 24 * 60;
            for (Window w : entry.getValue()) {
                long start = dayStart + w.open().getHour() * 60L + w.open().getMinute();
                spans.add(new Span(entry.getKey().name().toLowerCase(Locale.ROOT) + " " + w, start, start + w.minutes()));
            }
        }
        spans.sort((a, b) -> Long.compare(a.start(), b.start()));
        for (int i = 0; i < spans.size(); i++) {
            for (int j = i + 1; j < spans.size(); j++) {
                Span a = spans.get(i);
                Span b = spans.get(j);
                // The week is circular: a Sunday-night window can run into Monday morning.
                boolean overlap = overlaps(a.start(), a.end(), b.start(), b.end())
                        || overlaps(a.start() + week, a.end() + week, b.start(), b.end())
                        || overlaps(a.start(), a.end(), b.start() + week, b.end() + week);
                if (overlap) {
                    errors.add("weekly windows overlap: " + a.label() + " and " + b.label());
                }
            }
        }
        // A one-off must not overlap a weekly session that actually happens (i.e. isn't skipped).
        for (OneOff o : config.oneOff()) {
            java.time.LocalDateTime oStart = o.date().atTime(o.window().open());
            java.time.LocalDateTime oEnd = oStart.plusMinutes(o.window().minutes());
            for (LocalDate day = o.date().minusDays(1); !day.isAfter(o.date().plusDays(1)); day = day.plusDays(1)) {
                if (config.skip().contains(day)) {
                    continue;
                }
                for (Window w : config.weekly().getOrDefault(day.getDayOfWeek(), List.of())) {
                    java.time.LocalDateTime wStart = day.atTime(w.open());
                    java.time.LocalDateTime wEnd = wStart.plusMinutes(w.minutes());
                    if (oStart.isBefore(wEnd) && wStart.isBefore(oEnd)) {
                        errors.add("one_off " + o.date() + " " + o.window() + " overlaps the weekly "
                                + day.getDayOfWeek().name().toLowerCase(Locale.ROOT) + " " + w
                                + " session (add " + day + " to skip, or change the times)");
                    }
                }
            }
        }

        List<OneOff> sorted = new ArrayList<>(config.oneOff());
        sorted.sort((a, b) -> a.date().atTime(a.window().open()).compareTo(b.date().atTime(b.window().open())));
        for (int i = 0; i + 1 < sorted.size(); i++) {
            OneOff a = sorted.get(i);
            OneOff b = sorted.get(i + 1);
            if (a.date().atTime(a.window().open()).plusMinutes(a.window().minutes())
                    .isAfter(b.date().atTime(b.window().open()))) {
                errors.add("one_off sessions overlap: " + a.date() + " " + a.window() + " and " + b.date() + " " + b.window());
            }
        }
    }

    private static boolean overlaps(long s1, long e1, long s2, long e2) {
        return s1 < e2 && s2 < e1;
    }

    private static List<String> sorted(Set<String> s) {
        return s.stream().sorted().toList();
    }
}
