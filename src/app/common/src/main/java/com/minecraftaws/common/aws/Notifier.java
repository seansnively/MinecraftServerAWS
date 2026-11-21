package com.minecraftaws.common.aws;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.PublishRequest;

/** Sends a short message to the operator (SNS email). Never throws: alerts must not break the main flow. */
public interface Notifier {

    void notify(String subject, String message);

    static Notifier sns(SnsClient sns, String topicArn) {
        Logger log = LoggerFactory.getLogger(Notifier.class);
        return (subject, message) -> {
            try {
                // SNS email subjects: <100 chars, no newlines.
                String s = subject.replaceAll("[\\r\\n]+", " ");
                sns.publish(PublishRequest.builder().topicArn(topicArn)
                        .subject(s.length() > 99 ? s.substring(0, 99) : s).message(message).build());
            } catch (RuntimeException e) {
                log.warn("Could not send alert '{}': {}", subject, e.toString());
            }
        };
    }

    static Notifier logOnly() {
        Logger log = LoggerFactory.getLogger(Notifier.class);
        return (subject, message) -> log.info("ALERT {}: {}", subject, message);
    }
}
