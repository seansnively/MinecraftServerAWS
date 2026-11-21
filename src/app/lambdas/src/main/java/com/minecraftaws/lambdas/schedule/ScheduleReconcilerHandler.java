package com.minecraftaws.lambdas.schedule;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import java.util.Map;

/**
 * Triggered by changes to the SSM schedule parameter. Validates the human-readable schedule
 * YAML and syncs the EventBridge Scheduler group (update / start / stop schedules per window).
 * Invalid YAML leaves existing schedules untouched and raises an alert.
 *
 * <p>Implemented in Phase 3.10 (see claude/notes/design.md section 4).
 */
public final class ScheduleReconcilerHandler implements RequestHandler<Map<String, Object>, String> {

    @Override
    public String handleRequest(Map<String, Object> event, Context context) {
        throw new UnsupportedOperationException("Schedule reconciler not implemented yet");
    }
}
