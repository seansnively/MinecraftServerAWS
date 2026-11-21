package com.minecraftaws.lambdas.schedule;

import static org.assertj.core.api.Assertions.assertThat;

import com.minecraftaws.lambdas.schedule.SessionPlanner.Action;
import com.minecraftaws.lambdas.schedule.SessionPlanner.Kind;
import com.minecraftaws.lambdas.schedule.SessionPlanner.Session;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class SessionPlannerTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");

    private static ScheduleConfig config(String body) throws ScheduleValidationException {
        return ScheduleParser.parse("timezone: America/New_York\n" + body);
    }

    private static Instant ny(String localDateTime) {
        return ZonedDateTime.of(java.time.LocalDateTime.parse(localDateTime), NY).toInstant();
    }

    @Test
    void weeklyWindowProducesUpdateStartStopInOrder() throws Exception {
        // Wed 2026-11-25 noon; next Friday is 2026-11-27.
        List<Action> actions = SessionPlanner.actions(
                config("weekly: { friday: [\"19:00-23:00\"] }"), ny("2026-11-25T12:00"), Duration.ofDays(3), true);

        assertThat(actions).extracting(Action::name)
                .containsExactly("update-20261127T1840", "start-20261127T1850", "stop-20261127T2300");
    }

    @Test
    void namesAreLocalTimeAndIgnoreDstOffset() throws Exception {
        // 2026-11-01 is the US fall-back day; 2026-03-08 spring-forward. Sunday sessions on both sides keep 19:00 local.
        var c = config("weekly: { sunday: [\"19:00-21:00\"] }");
        List<Session> sessions = SessionPlanner.sessions(c, ny("2026-10-24T00:00"), Duration.ofDays(14));

        assertThat(sessions).hasSize(2);
        assertThat(sessions.get(0).open().getOffset().getTotalSeconds()).isEqualTo(-4 * 3600); // EDT
        assertThat(sessions.get(1).open().getOffset().getTotalSeconds()).isEqualTo(-5 * 3600); // EST
        assertThat(sessions).allSatisfy(s -> assertThat(s.open().getHour()).isEqualTo(19));
    }

    @Test
    void springForwardWeekKeepsLocalTimes() throws Exception {
        var c = config("weekly: { saturday: [\"20:00-23:00\"], sunday: [\"19:00-21:00\"] }");
        List<Session> sessions = SessionPlanner.sessions(c, ny("2026-03-07T00:00"), Duration.ofDays(2));

        assertThat(sessions).extracting(s -> s.open().toLocalDateTime().toString())
                .containsExactly("2026-03-07T20:00", "2026-03-08T19:00");
        assertThat(Duration.between(sessions.get(0).open(), sessions.get(1).open())).isEqualTo(Duration.ofHours(22));
    }

    @Test
    void midnightCrossingWindowStopsNextDay() throws Exception {
        List<Action> actions = SessionPlanner.actions(
                config("weekly: { saturday: [\"20:00-01:00\"] }"), ny("2026-11-28T08:00"), Duration.ofDays(1), false);

        assertThat(actions).extracting(Action::name).containsExactly("start-20261128T1950", "stop-20261129T0100");
    }

    @Test
    void skippedDateHasNoWeeklySessionButOneOffStillRuns() throws Exception {
        var c = config("""
                weekly: { friday: ["19:00-23:00"] }
                one_off: [ { date: 2026-12-26, window: "12:00-20:00" } ]
                skip: [ 2026-12-25 ]
                """);
        List<Session> sessions = SessionPlanner.sessions(c, ny("2026-12-20T00:00"), Duration.ofDays(14));

        assertThat(sessions).extracting(s -> s.open().toLocalDateTime().toString())
                .containsExactly("2026-12-26T12:00", "2027-01-01T19:00");
    }

    @Test
    void sessionInProgressKeepsOnlyItsStop() throws Exception {
        // Reconcile runs Friday 21:00, mid-session: never start the server just because a reconcile happened.
        List<Action> actions = SessionPlanner.actions(
                config("weekly: { friday: [\"19:00-23:00\"] }"), ny("2026-11-27T21:00"), Duration.ofDays(1), true);

        assertThat(actions).extracting(Action::kind).containsExactly(Kind.STOP);
    }

    @Test
    void actionsTooCloseToNowAreDropped() throws Exception {
        // 18:49: the 18:50 start is under the 2-minute lead, so only the stop remains.
        List<Action> actions = SessionPlanner.actions(
                config("weekly: { friday: [\"19:00-23:00\"] }"), ny("2026-11-27T18:49"), Duration.ofDays(1), true);

        assertThat(actions).extracting(Action::name).containsExactly("stop-20261127T2300");
    }

    @Test
    void pinnedVersionPolicyOmitsUpdates() throws Exception {
        List<Action> actions = SessionPlanner.actions(
                config("weekly: { friday: [\"19:00-23:00\"] }"), ny("2026-11-25T12:00"), Duration.ofDays(3), false);

        assertThat(actions).extracting(Action::kind).doesNotContain(Kind.UPDATE);
    }

    @Test
    void horizonCoversThreeWeeksOfFridays() throws Exception {
        List<Session> sessions = SessionPlanner.sessions(
                config("weekly: { friday: [\"19:00-23:00\"] }"), ny("2026-11-25T12:00"), SessionPlanner.DEFAULT_HORIZON);

        assertThat(sessions).hasSize(3);
    }

    @Test
    void emptyScheduleMeansManualOnly() throws Exception {
        assertThat(SessionPlanner.actions(config("weekly: {}"), ny("2026-11-25T12:00"), Duration.ofDays(21), true)).isEmpty();
    }
}
