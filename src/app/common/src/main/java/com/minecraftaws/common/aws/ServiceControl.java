package com.minecraftaws.common.aws;

import software.amazon.awssdk.services.ecs.EcsClient;
import software.amazon.awssdk.services.ecs.model.UpdateServiceRequest;

/** Lets a container turn its own ECS service off (e.g. restore refusing to start on an older version). */
public interface ServiceControl {

    void stopService();

    static ServiceControl ecs(EcsClient ecs, String cluster, String service) {
        return () -> ecs.updateService(UpdateServiceRequest.builder().cluster(cluster).service(service).desiredCount(0).build());
    }
}
