package com.minecraftaws.lambdas.schedule;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.minecraftaws.lambdas.schedule.SessionPlanner.Session;
import java.time.Clock;
import java.time.Duration;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.scheduler.SchedulerClient;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.PublishRequest;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.model.GetParameterRequest;

/**
 * Schedule reconciler Lambda. Invocations:
 *
 * <ul>
 *   <li>{@code {"validate": "<yaml>"}}: validate only, no changes (used by {@code mc schedule check/edit}).
 *       Returns {@code valid}, {@code errors} and a human-readable list of the next sessions.
 *   <li>Anything else (SSM "Parameter Store Change" event, the nightly top-up, the deploy-time trigger):
 *       read the schedule parameter, validate, and reconcile the Scheduler group. If the YAML is invalid,
 *       existing schedules are left untouched and an alert is published.
 * </ul>
 */
public final class ScheduleReconcilerHandler implements RequestHandler<Map<String, Object>, Map<String, Object>> {

    private static final Logger LOG = LoggerFactory.getLogger(ScheduleReconcilerHandler.class);
    private static final DateTimeFormatter HUMAN = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a", Locale.US);
    private static final DateTimeFormatter HUMAN_TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.US);

    private final ReconcilerSettings settings;
    private final SsmClient ssm;
    private final SnsClient sns;
    private final ScheduleReconciler reconciler;
    private final Clock clock;

    /** Lambda runtime constructor. */
    public ScheduleReconcilerHandler() {
        this(ReconcilerSettings.fromEnvironment(System.getenv()),
                SsmClient.builder().httpClient(UrlConnectionHttpClient.create()).build(),
                SnsClient.builder().httpClient(UrlConnectionHttpClient.create()).build(),
                SchedulerClient.builder().httpClient(UrlConnectionHttpClient.create()).build(),
                Clock.systemUTC());
    }

    ScheduleReconcilerHandler(ReconcilerSettings settings, SsmClient ssm, SnsClient sns, SchedulerClient scheduler, Clock clock) {
        this.settings = settings;
        this.ssm = ssm;
        this.sns = sns;
        this.reconciler = new ScheduleReconciler(scheduler, settings);
        this.clock = clock;
    }

    @Override
    public Map<String, Object> handleRequest(Map<String, Object> event, Context context) {
        if (event != null && event.get("validate") instanceof String yaml) {
            return validate(yaml);
        }
        String yaml = ssm.getParameter(GetParameterRequest.builder().name(settings.scheduleParameter()).build())
                .parameter().value();
        ScheduleConfig config;
        try {
            config = ScheduleParser.parse(yaml);
        } catch (ScheduleValidationException e) {
            LOG.warn("Schedule in {} is invalid; leaving existing schedules unchanged. {}", settings.scheduleParameter(), e.getMessage());
            sns.publish(PublishRequest.builder().topicArn(settings.alertTopicArn())
                    .subject("Minecraft schedule NOT updated: please fix it")
                    .message("The new Minecraft schedule has problems, so the old schedule is still in effect.\n\n"
                            + e.getMessage() + "\n\nFix it with:  mc schedule edit")
                    .build());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("valid", false);
            out.put("errors", e.errors());
            return out;
        }
        var result = reconciler.reconcile(
                SessionPlanner.actions(config, clock.instant(), SessionPlanner.DEFAULT_HORIZON, settings.includeUpdates()),
                config.timezone().getId());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("valid", true);
        out.put("created", result.created());
        out.put("deleted", result.deleted());
        out.put("unchanged", result.unchanged());
        return out;
    }

    Map<String, Object> validate(String yaml) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> errors;
        List<String> next;
        try {
            ScheduleConfig config = ScheduleParser.parse(yaml);
            errors = List.of();
            next = describe(SessionPlanner.sessions(config, clock.instant(), Duration.ofDays(14)));
        } catch (ScheduleValidationException e) {
            errors = e.errors();
            next = List.of();
        }
        out.put("valid", errors.isEmpty());
        out.put("errors", errors);
        out.put("nextSessions", next);
        out.put("report", report(errors, next));
        return out;
    }

    /**
     * The same result as base64 plain text ("VALID"/"INVALID", then "ERROR: ..." / "NEXT: ..." lines), so the
     * bash operator script can read it without a JSON parser.
     */
    static String report(List<String> errors, List<String> next) {
        StringBuilder sb = new StringBuilder(errors.isEmpty() ? "VALID" : "INVALID").append('\n');
        errors.forEach(e -> sb.append("ERROR: ").append(e.replace('\n', ' ')).append('\n'));
        next.forEach(n -> sb.append("NEXT: ").append(n).append('\n'));
        return java.util.Base64.getEncoder().encodeToString(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** e.g. "Fri Nov 27, 7:00 PM - 11:00 PM". */
    static List<String> describe(List<Session> sessions) {
        return sessions.stream()
                .map(s -> HUMAN.format(s.open()) + " - "
                        + (s.close().toLocalDate().equals(s.open().toLocalDate()) ? HUMAN_TIME : HUMAN).format(s.close()))
                .toList();
    }
}
