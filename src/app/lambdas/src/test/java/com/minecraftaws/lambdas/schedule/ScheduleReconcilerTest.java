package com.minecraftaws.lambdas.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.minecraftaws.lambdas.schedule.SessionPlanner.Action;
import com.minecraftaws.lambdas.schedule.SessionPlanner.Kind;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.scheduler.SchedulerClient;
import software.amazon.awssdk.services.scheduler.model.ActionAfterCompletion;
import software.amazon.awssdk.services.scheduler.model.CreateScheduleRequest;
import software.amazon.awssdk.services.scheduler.model.DeleteScheduleRequest;
import software.amazon.awssdk.services.scheduler.model.FlexibleTimeWindowMode;
import software.amazon.awssdk.services.scheduler.model.LaunchType;
import software.amazon.awssdk.services.scheduler.model.ListSchedulesRequest;
import software.amazon.awssdk.services.scheduler.model.ListSchedulesResponse;
import software.amazon.awssdk.services.scheduler.model.ResourceNotFoundException;
import software.amazon.awssdk.services.scheduler.model.ScheduleSummary;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.PublishRequest;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.model.GetParameterRequest;
import software.amazon.awssdk.services.ssm.model.GetParameterResponse;
import software.amazon.awssdk.services.ssm.model.Parameter;

class ScheduleReconcilerTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final ReconcilerSettings SETTINGS = new ReconcilerSettings(
            "minecraft-friends", "/minecraft/friends/schedule",
            "arn:aws:ecs:us-east-1:111111111111:cluster/mc", "mc-service",
            "arn:aws:iam::111111111111:role/scheduler", "arn:aws:ecs:us-east-1:111111111111:task-definition/updater:3",
            List.of("subnet-a", "subnet-b"), "sg-1", true, "arn:aws:sns:us-east-1:111111111111:alerts");

    private SchedulerClient scheduler;
    private ScheduleReconciler reconciler;

    @BeforeEach
    void setUp() {
        scheduler = mock(SchedulerClient.class);
        reconciler = new ScheduleReconciler(scheduler, SETTINGS);
    }

    private void existing(String... names) {
        when(scheduler.listSchedules(any(ListSchedulesRequest.class))).thenReturn(ListSchedulesResponse.builder()
                .schedules(java.util.Arrays.stream(names).map(n -> ScheduleSummary.builder().name(n).build()).toList())
                .build());
    }

    private static Action action(Kind kind, String local) {
        return new Action(kind, ZonedDateTime.of(LocalDateTime.parse(local), NY));
    }

    @Test
    void createsMissingDeletesStaleKeepsExisting() {
        existing("start-20261127T1850", "stop-20261120T2300");

        var result = reconciler.reconcile(List.of(
                action(Kind.START, "2026-11-27T18:50"), action(Kind.STOP, "2026-11-27T23:00")), "America/New_York");

        assertThat(result.created()).containsExactly("stop-20261127T2300");
        assertThat(result.deleted()).containsExactly("stop-20261120T2300");
        assertThat(result.unchanged()).isEqualTo(1);
        ArgumentCaptor<DeleteScheduleRequest> del = ArgumentCaptor.forClass(DeleteScheduleRequest.class);
        verify(scheduler).deleteSchedule(del.capture());
        assertThat(del.getValue().groupName()).isEqualTo("minecraft-friends");
    }

    @Test
    void startAndStopCallEcsUpdateServiceDirectly() {
        existing();
        reconciler.reconcile(List.of(action(Kind.START, "2026-11-27T18:50"), action(Kind.STOP, "2026-11-27T23:00")),
                "America/New_York");

        ArgumentCaptor<CreateScheduleRequest> req = ArgumentCaptor.forClass(CreateScheduleRequest.class);
        verify(scheduler, times(2)).createSchedule(req.capture());
        CreateScheduleRequest start = req.getAllValues().get(0);

        assertThat(start.name()).isEqualTo("start-20261127T1850");
        assertThat(start.scheduleExpression()).isEqualTo("at(2026-11-27T18:50:00)");
        assertThat(start.scheduleExpressionTimezone()).isEqualTo("America/New_York");
        assertThat(start.flexibleTimeWindow().mode()).isEqualTo(FlexibleTimeWindowMode.OFF);
        assertThat(start.actionAfterCompletion()).isEqualTo(ActionAfterCompletion.DELETE);
        assertThat(start.target().arn()).isEqualTo("arn:aws:scheduler:::aws-sdk:ecs:updateService");
        assertThat(start.target().input())
                .isEqualTo("{\"Cluster\":\"arn:aws:ecs:us-east-1:111111111111:cluster/mc\",\"Service\":\"mc-service\",\"DesiredCount\":1}");
        assertThat(req.getAllValues().get(1).target().input()).endsWith("\"DesiredCount\":0}");
    }

    @Test
    void updateRunsTheFargateUpdaterTask() {
        existing();
        reconciler.reconcile(List.of(action(Kind.UPDATE, "2026-11-27T18:40")), "America/New_York");

        ArgumentCaptor<CreateScheduleRequest> req = ArgumentCaptor.forClass(CreateScheduleRequest.class);
        verify(scheduler).createSchedule(req.capture());
        var target = req.getValue().target();

        assertThat(target.arn()).isEqualTo(SETTINGS.clusterArn());
        assertThat(target.ecsParameters().launchType()).isEqualTo(LaunchType.FARGATE);
        assertThat(target.ecsParameters().taskDefinitionArn()).isEqualTo(SETTINGS.updaterTaskDefinitionArn());
        assertThat(target.ecsParameters().networkConfiguration().awsvpcConfiguration().subnets()).containsExactly("subnet-a", "subnet-b");
        assertThat(target.ecsParameters().networkConfiguration().awsvpcConfiguration().assignPublicIpAsString()).isEqualTo("ENABLED");
    }

    @Test
    void scheduleThatFiredMeanwhileIsNotAnError() {
        existing("stop-20261120T2300");
        when(scheduler.deleteSchedule(any(DeleteScheduleRequest.class)))
                .thenThrow(ResourceNotFoundException.builder().message("gone").build());

        var result = reconciler.reconcile(List.of(), "America/New_York");

        assertThat(result.deleted()).isEmpty();
    }

    @Test
    void followsListPagination() {
        when(scheduler.listSchedules(any(ListSchedulesRequest.class)))
                .thenReturn(ListSchedulesResponse.builder().schedules(ScheduleSummary.builder().name("a").build()).nextToken("t").build())
                .thenReturn(ListSchedulesResponse.builder().schedules(ScheduleSummary.builder().name("b").build()).build());

        var result = reconciler.reconcile(List.of(), "America/New_York");

        assertThat(result.deleted()).containsExactlyInAnyOrder("a", "b");
        verify(scheduler, times(2)).listSchedules(any(ListSchedulesRequest.class));
    }

    @Test
    void handlerLeavesSchedulesAloneAndAlertsWhenYamlIsInvalid() {
        SsmClient ssm = mock(SsmClient.class);
        SnsClient sns = mock(SnsClient.class);
        when(ssm.getParameter(any(GetParameterRequest.class))).thenReturn(GetParameterResponse.builder()
                .parameter(Parameter.builder().value("timezone: America/New_York\nweekly: { friday: [\"7pm-11pm\"] }").build()).build());
        var handler = new ScheduleReconcilerHandler(SETTINGS, ssm, sns, scheduler, Clock.systemUTC());

        Map<String, Object> out = handler.handleRequest(Map.of("source", "aws.ssm"), null);

        assertThat(out).containsEntry("valid", false);
        verify(scheduler, never()).listSchedules(any(ListSchedulesRequest.class));
        verify(scheduler, never()).createSchedule(any(CreateScheduleRequest.class));
        ArgumentCaptor<PublishRequest> pub = ArgumentCaptor.forClass(PublishRequest.class);
        verify(sns).publish(pub.capture());
        assertThat(pub.getValue().message()).contains("is not HH:MM-HH:MM").contains("mc schedule edit");
    }

    @Test
    void handlerReconcilesAValidSchedule() {
        SsmClient ssm = mock(SsmClient.class);
        when(ssm.getParameter(any(GetParameterRequest.class))).thenReturn(GetParameterResponse.builder()
                .parameter(Parameter.builder().value("timezone: America/New_York\nweekly: { friday: [\"19:00-23:00\"] }").build()).build());
        existing();
        Clock wednesday = Clock.fixed(Instant.parse("2026-11-25T17:00:00Z"), ZoneOffset.UTC);
        var handler = new ScheduleReconcilerHandler(SETTINGS, ssm, mock(SnsClient.class), scheduler, wednesday);

        Map<String, Object> out = handler.handleRequest(Map.of(), null);

        assertThat(out).containsEntry("valid", true);
        assertThat((List<?>) out.get("created")).hasSize(9); // 3 Fridays x (update, start, stop)
    }

    @Test
    void validateModeReturnsErrorsOrUpcomingSessionsWithoutTouchingAws() {
        SsmClient ssm = mock(SsmClient.class);
        Clock wednesday = Clock.fixed(Instant.parse("2026-11-25T17:00:00Z"), ZoneOffset.UTC);
        var handler = new ScheduleReconcilerHandler(SETTINGS, ssm, mock(SnsClient.class), scheduler, wednesday);

        Map<String, Object> ok = handler.handleRequest(
                Map.of("validate", "timezone: America/New_York\nweekly: { saturday: [\"20:00-01:00\"] }"), null);
        Map<String, Object> bad = handler.handleRequest(Map.of("validate", "weekly: {}"), null);

        assertThat(ok).containsEntry("valid", true);
        assertThat((List<?>) ok.get("nextSessions")).first().isEqualTo("Sat Nov 28, 8:00 PM - Sun Nov 29, 1:00 AM");
        assertThat(bad).containsEntry("valid", false);
        String report = new String(java.util.Base64.getDecoder().decode((String) bad.get("report")), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(report).startsWith("INVALID\nERROR: timezone is missing");
        String okReport = new String(java.util.Base64.getDecoder().decode((String) ok.get("report")), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(okReport).startsWith("VALID\nNEXT: Sat Nov 28, 8:00 PM - Sun Nov 29, 1:00 AM\n");
        verify(ssm, never()).getParameter(any(GetParameterRequest.class));
        verify(scheduler, never()).listSchedules(any(ListSchedulesRequest.class));
    }
}
