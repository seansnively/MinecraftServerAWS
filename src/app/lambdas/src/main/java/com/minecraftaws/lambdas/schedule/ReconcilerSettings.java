package com.minecraftaws.lambdas.schedule;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Deployment-specific values the reconciler needs; injected by CDK as Lambda environment variables.
 *
 * @param scheduleGroup        EventBridge Scheduler group owned exclusively by the reconciler
 * @param scheduleParameter    SSM parameter holding the schedule YAML
 * @param clusterArn           ECS cluster running the server service (and the updater task)
 * @param serviceName          ECS service whose desiredCount is the single start/stop knob
 * @param schedulerRoleArn     role EventBridge Scheduler assumes to call ECS
 * @param updaterTaskDefinitionArn Fargate task definition of the pre-open updater
 * @param updaterSubnets       public subnets for the updater task
 * @param updaterSecurityGroup egress-only security group for the updater task
 * @param includeUpdates       false when versionPolicy is {@code pinned}
 * @param alertTopicArn        SNS topic for "your schedule is invalid" alerts
 */
public record ReconcilerSettings(
        String scheduleGroup,
        String scheduleParameter,
        String clusterArn,
        String serviceName,
        String schedulerRoleArn,
        String updaterTaskDefinitionArn,
        List<String> updaterSubnets,
        String updaterSecurityGroup,
        boolean includeUpdates,
        String alertTopicArn) {

    public ReconcilerSettings {
        updaterSubnets = List.copyOf(updaterSubnets);
    }

    public static ReconcilerSettings fromEnvironment(Map<String, String> env) {
        return new ReconcilerSettings(
                require(env, "SCHEDULE_GROUP"),
                require(env, "SCHEDULE_PARAMETER"),
                require(env, "CLUSTER_ARN"),
                require(env, "SERVICE_NAME"),
                require(env, "SCHEDULER_ROLE_ARN"),
                require(env, "UPDATER_TASK_DEFINITION_ARN"),
                Arrays.stream(require(env, "UPDATER_SUBNETS").split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList(),
                require(env, "UPDATER_SECURITY_GROUP"),
                Boolean.parseBoolean(env.getOrDefault("INCLUDE_UPDATES", "true")),
                require(env, "ALERT_TOPIC_ARN"));
    }

    private static String require(Map<String, String> env, String key) {
        String v = env.get(key);
        if (v == null || v.isBlank()) {
            throw new IllegalStateException("Missing environment variable " + key);
        }
        return Objects.requireNonNull(v);
    }
}
