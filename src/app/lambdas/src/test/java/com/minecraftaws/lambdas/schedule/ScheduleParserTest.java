package com.minecraftaws.lambdas.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.minecraftaws.lambdas.schedule.ScheduleConfig.Window;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ScheduleParserTest {

    private static final String HEADER = "timezone: America/New_York\n";

    private static ScheduleConfig parse(String yaml) throws ScheduleValidationException {
        return ScheduleParser.parse(yaml);
    }

    private static void assertInvalid(String yaml, String expectedFragment) {
        assertThatThrownBy(() -> parse(yaml))
                .isInstanceOf(ScheduleValidationException.class)
                .satisfies(e -> assertThat(((ScheduleValidationException) e).errors())
                        .anySatisfy(msg -> assertThat(msg).contains(expectedFragment)));
    }

    @Test
    void parsesTheDesignExample() throws Exception {
        ScheduleConfig c = parse(HEADER + """
                start_early_minutes: 10
                update_check_minutes: 20
                weekly:
                  friday:   ["19:00-23:30"]
                  saturday: ["14:00-18:00", "20:00-01:00"]
                one_off:
                  - date: 2026-12-27
                    window: "12:00-19:00"
                skip:
                  - 2026-12-25
                """);

        assertThat(c.timezone()).isEqualTo(ZoneId.of("America/New_York"));
        assertThat(c.weekly().get(DayOfWeek.FRIDAY)).containsExactly(new Window(LocalTime.of(19, 0), LocalTime.of(23, 30)));
        assertThat(c.weekly().get(DayOfWeek.SATURDAY)).hasSize(2);
        assertThat(c.weekly().get(DayOfWeek.SATURDAY).get(1).crossesMidnight()).isTrue();
        assertThat(c.oneOff()).hasSize(1);
        assertThat(c.skip()).containsExactly(LocalDate.of(2026, 12, 25));
    }

    @Test
    void theCheckedInSeedScheduleIsValid() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/seed-schedule.yaml")) {
            assertThat(in).as("seed-schedule.yaml copied from src/CDK/config by the build").isNotNull();
            ScheduleConfig c = parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            assertThat(c.timezone().getId()).isEqualTo("America/New_York");
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void appliesDefaultsAndAcceptsEmptySchedule() throws Exception {
        ScheduleConfig c = parse(HEADER + "weekly: {}\n");

        assertThat(c.startEarlyMinutes()).isEqualTo(10);
        assertThat(c.updateCheckMinutes()).isEqualTo(20);
        assertThat(c.weekly()).isEmpty();
        assertThat(c.oneOff()).isEmpty();
    }

    @Test
    void acceptsDayNamesInAnyCaseAndASingleWindowString() throws Exception {
        ScheduleConfig c = parse(HEADER + "weekly:\n  Friday: \"19:00-23:00\"\n");

        assertThat(c.weekly()).containsKey(DayOfWeek.FRIDAY);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            missing timezone           | weekly: {}                                                     | timezone is missing
            unknown timezone           | timezone: Mars/Olympus                                         | not a known time zone
            typo in a setting          | timezone: America/New_York\\nweekley: {}                       | unknown setting 'weekley'
            12-hour time               | timezone: America/New_York\\nweekly: { friday: ["7pm-11pm"] }  | is not HH:MM-HH:MM
            impossible time            | timezone: America/New_York\\nweekly: { friday: ["25:00-26:00"] } | impossible time
            bad weekday                | timezone: America/New_York\\nweekly: { fri: ["19:00-23:00"] }  | not a day of the week
            too short                  | timezone: America/New_York\\nweekly: { friday: ["19:00-19:15"] } | shorter than 30 minutes
            DST hour (close)           | timezone: America/New_York\\nweekly: { friday: ["22:00-02:30"] } | between 02:00 and 02:59
            DST hour (via early start) | timezone: America/New_York\\nweekly: { friday: ["03:10-05:00"] } | between 02:00 and 02:59
            update not before start    | timezone: America/New_York\\nstart_early_minutes: 20\\nupdate_check_minutes: 20 | must be larger than start_early_minutes
            overlapping same day       | timezone: America/New_York\\nweekly: { friday: ["18:00-21:00", "20:00-23:00"] } | weekly windows overlap
            overlap across midnight    | timezone: America/New_York\\nweekly: { friday: ["20:00-01:00"], saturday: ["00:30-03:30"] } | weekly windows overlap
            overlap across week end    | timezone: America/New_York\\nweekly: { sunday: ["22:00-04:00"], monday: ["03:00-06:00"] } | weekly windows overlap
            bad one-off date           | timezone: America/New_York\\none_off: [ { date: 2026-13-01, window: "12:00-14:00" } ] | is not a date
            one-off missing window     | timezone: America/New_York\\none_off: [ { date: 2026-12-01 } ] | needs exactly 'date' and 'window'
            one-off overlaps weekly    | timezone: America/New_York\\nweekly: { saturday: ["14:00-18:00"] }\\none_off: [ { date: 2026-11-28, window: "12:00-15:00" } ] | overlaps the weekly saturday
            bad skip date              | timezone: America/New_York\\nskip: [ "christmas" ]              | is not a date
            not yaml                   | timezone: [unclosed                                            | not valid YAML
            """)
    void reportsReadableErrors(String name, String yaml, String expected) {
        assertInvalid(yaml.replace("\\n", "\n"), expected);
    }

    @Test
    void oneOffOnASkippedDayMayReplaceTheWeeklySession() throws Exception {
        ScheduleConfig c = parse(HEADER + """
                weekly: { saturday: ["14:00-18:00"] }
                one_off: [ { date: 2026-11-28, window: "12:00-15:00" } ]
                skip: [ 2026-11-28 ]
                """);

        assertThat(c.oneOff()).hasSize(1);
    }

    @Test
    void reportsAllProblemsAtOnce() {
        assertThatThrownBy(() -> parse("weekly: { fri: [\"7pm\"] }\nfoo: 1\n"))
                .isInstanceOf(ScheduleValidationException.class)
                .satisfies(e -> assertThat(((ScheduleValidationException) e).errors()).hasSizeGreaterThanOrEqualTo(3));
    }

    @Test
    void midnightCrossingWindowLengthIsComputedAcrossDays() {
        assertThat(new Window(LocalTime.of(20, 0), LocalTime.of(1, 0)).minutes()).isEqualTo(5 * 60);
    }
}
