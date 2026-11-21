package com.minecraftaws.lambdas.eip;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import java.util.Map;

/**
 * Invoked by the ASG EC2_INSTANCE_LAUNCHING lifecycle hook (via EventBridge). Associates the
 * server's Elastic IP with the new instance, then completes the lifecycle action so the instance
 * goes InService and the ECS task can start on the fixed address.
 *
 * <p>Implemented in Phase 3.12 (see claude/notes/design.md section 1).
 */
public final class EipAttacherHandler implements RequestHandler<Map<String, Object>, String> {

    @Override
    public String handleRequest(Map<String, Object> event, Context context) {
        throw new UnsupportedOperationException("EIP attacher not implemented yet");
    }
}
