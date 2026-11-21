package com.minecraftaws.lambdas.schedule;

import com.minecraftaws.lambdas.schedule.SessionPlanner.Action;
import com.minecraftaws.lambdas.schedule.SessionPlanner.Kind;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.scheduler.SchedulerClient;
import software.amazon.awssdk.services.scheduler.model.ActionAfterCompletion;
import software.amazon.awssdk.services.scheduler.model.AssignPublicIp;
import software.amazon.awssdk.services.scheduler.model.AwsVpcConfiguration;
import software.amazon.awssdk.services.scheduler.model.ConflictException;
import software.amazon.awssdk.services.scheduler.model.CreateScheduleRequest;
import software.amazon.awssdk.services.scheduler.model.DeleteScheduleRequest;
import software.amazon.awssdk.services.scheduler.model.EcsParameters;
import software.amazon.awssdk.services.scheduler.model.FlexibleTimeWindow;
import software.amazon.awssdk.services.scheduler.model.FlexibleTimeWindowMode;
import software.amazon.awssdk.services.scheduler.model.LaunchType;
import software.amazon.awssdk.services.scheduler.model.ListSchedulesRequest;
import software.amazon.awssdk.services.scheduler.model.ListSchedulesResponse;
import software.amazon.awssdk.services.scheduler.model.NetworkConfiguration;
import software.amazon.awssdk.services.scheduler.model.ResourceNotFoundException;
import software.amazon.awssdk.services.scheduler.model.RetryPolicy;
import software.amazon.awssdk.services.scheduler.model.ScheduleSummary;
import software.amazon.awssdk.services.scheduler.model.Target;

/**
 * Makes the Scheduler group contain exactly the planned one-time actions: creates missing ones and deletes
 * ones no longer planned. Names encode kind + local time, so this is a set difference. Fired schedules
 * delete themselves ({@code ActionAfterCompletion=DELETE}).
 */
public final class ScheduleReconciler {

    private static final Logger LOG = LoggerFactory.getLogger(ScheduleReconciler.class);
    /** Universal target that calls ECS UpdateService directly (no Lambda in the start/stop path). */
    static final String ECS_UPDATE_SERVICE_ARN = "arn:aws:scheduler:::aws-sdk:ecs:updateService";
    private static final DateTimeFormatter AT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    public record Result(List<String> created, List<String> deleted, int unchanged) {}

    private final SchedulerClient scheduler;
    private final ReconcilerSettings settings;

    public ScheduleReconciler(SchedulerClient scheduler, ReconcilerSettings settings) {
        this.scheduler = scheduler;
        this.settings = settings;
    }

    public Result reconcile(List<Action> planned, String zoneId) {
        Map<String, Action> desired = new LinkedHashMap<>();
        for (Action a : planned) {
            desired.put(a.name(), a);
        }
        Set<String> existing = listExisting();

        List<String> deleted = new ArrayList<>();
        for (String name : existing) {
            if (!desired.containsKey(name)) {
                try {
                    scheduler.deleteSchedule(DeleteScheduleRequest.builder().groupName(settings.scheduleGroup()).name(name).build());
                    deleted.add(name);
                } catch (ResourceNotFoundException e) {
                    LOG.info("Schedule {} already gone", name); // fired and self-deleted meanwhile
                }
            }
        }
        List<String> created = new ArrayList<>();
        int unchanged = 0;
        for (Action a : desired.values()) {
            if (existing.contains(a.name())) {
                unchanged++;
                continue;
            }
            try {
                create(a, zoneId);
                created.add(a.name());
            } catch (ConflictException e) {
                unchanged++; // created concurrently by an overlapping invocation
            }
        }
        LOG.info("Reconciled schedule group {}: created={} deleted={} unchanged={}",
                settings.scheduleGroup(), created, deleted, unchanged);
        return new Result(created, deleted, unchanged);
    }

    private Set<String> listExisting() {
        Set<String> names = new TreeSet<>();
        String token = null;
        do {
            String next = token;
            ListSchedulesResponse page = scheduler.listSchedules(
                    ListSchedulesRequest.builder().groupName(settings.scheduleGroup()).nextToken(next).build());
            page.schedules().stream().map(ScheduleSummary::name).forEach(names::add);
            token = page.nextToken();
        } while (token != null);
        return names;
    }

    private void create(Action a, String zoneId) {
        scheduler.createSchedule(CreateScheduleRequest.builder()
                .groupName(settings.scheduleGroup())
                .name(a.name())
                .description(describe(a))
                .scheduleExpression("at(" + AT.format(a.at().toLocalDateTime()) + ")")
                .scheduleExpressionTimezone(zoneId)
                .flexibleTimeWindow(FlexibleTimeWindow.builder().mode(FlexibleTimeWindowMode.OFF).build())
                .actionAfterCompletion(ActionAfterCompletion.DELETE)
                .target(target(a.kind()))
                .build());
    }

    Target target(Kind kind) {
        RetryPolicy retry = RetryPolicy.builder().maximumRetryAttempts(5).maximumEventAgeInSeconds(3600).build();
        return switch (kind) {
            case START, STOP -> Target.builder()
                    .arn(ECS_UPDATE_SERVICE_ARN)
                    .roleArn(settings.schedulerRoleArn())
                    .input(updateServiceInput(kind == Kind.START ? 1 : 0))
                    .retryPolicy(retry)
                    .build();
            case UPDATE -> Target.builder()
                    .arn(settings.clusterArn())
                    .roleArn(settings.schedulerRoleArn())
                    .ecsParameters(EcsParameters.builder()
                            .taskDefinitionArn(settings.updaterTaskDefinitionArn())
                            .launchType(LaunchType.FARGATE)
                            .taskCount(1)
                            .networkConfiguration(NetworkConfiguration.builder()
                                    .awsvpcConfiguration(AwsVpcConfiguration.builder()
                                            .subnets(settings.updaterSubnets())
                                            .securityGroups(settings.updaterSecurityGroup())
                                            .assignPublicIp(AssignPublicIp.ENABLED)
                                            .build())
                                    .build())
                            .build())
                    .retryPolicy(RetryPolicy.builder().maximumRetryAttempts(2).maximumEventAgeInSeconds(600).build())
                    .build();
        };
    }

    /** ECS UpdateService request body (PascalCase, as the universal target forwards it to the API). */
    String updateServiceInput(int desiredCount) {
        return "{\"Cluster\":\"" + settings.clusterArn() + "\",\"Service\":\"" + settings.serviceName()
                + "\",\"DesiredCount\":" + desiredCount + "}";
    }

    private static String describe(Action a) {
        String what = switch (a.kind()) {
            case UPDATE -> "Check for a Minecraft update (and back up first)";
            case START -> "Start the Minecraft server";
            case STOP -> "Stop the Minecraft server";
        };
        return what + " at " + a.at();
    }
}
