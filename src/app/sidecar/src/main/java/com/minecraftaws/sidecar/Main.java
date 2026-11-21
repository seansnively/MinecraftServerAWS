package com.minecraftaws.sidecar;

import com.minecraftaws.common.aws.Notifier;
import com.minecraftaws.common.aws.ObjectStore;
import com.minecraftaws.common.aws.Parameters;
import com.minecraftaws.common.aws.S3ObjectStore;
import com.minecraftaws.common.aws.ServiceControl;
import com.minecraftaws.common.aws.SsmParameters;
import com.minecraftaws.common.mojang.HttpMojangApi;
import com.minecraftaws.common.rcon.RconClient;
import com.minecraftaws.common.snapshot.SnapshotStore;
import com.minecraftaws.sidecar.backup.BackupRunner;
import com.minecraftaws.sidecar.backup.BackupService;
import com.minecraftaws.sidecar.backup.Metrics;
import com.minecraftaws.sidecar.players.UuidResolver;
import com.minecraftaws.sidecar.restore.RestoreCommand;
import com.minecraftaws.sidecar.update.UpdateCommand;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.ecs.EcsClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.ssm.SsmClient;

/**
 * Entry point for the Java container image. The ECS task definition picks the mode via the command:
 *
 * <ul>
 *   <li>{@code restore}: init container; pulls the active world from S3 into /data, then exits 0.
 *   <li>{@code backup}: long-running sidecar; 15-minute snapshots, player sync, metrics, final snapshot on SIGTERM.
 *   <li>{@code update}: pre-open Fargate task; Mojang version check, pre-update backup, bump the SSM version.
 * </ul>
 */
public final class Main {

    private static final Logger LOG = LoggerFactory.getLogger(Main.class);

    /** Exit code for bad command-line usage (sysexits EX_USAGE). */
    static final int EXIT_USAGE = 64;

    public enum Mode {
        RESTORE, BACKUP, UPDATE;

        static Optional<Mode> parse(String arg) {
            return Arrays.stream(values())
                    .filter(m -> m.name().equals(arg.toUpperCase(Locale.ROOT)))
                    .findFirst();
        }
    }

    private Main() {}

    public static void main(String[] args) {
        int code;
        try {
            code = run(args);
        } catch (Exception e) {
            LOG.error("Fatal error", e);
            code = 1;
        }
        System.exit(code);
    }

    static int run(String[] args) throws Exception {
        if (args.length != 1) {
            LOG.error("Usage: sidecar <restore|backup|update>");
            return EXIT_USAGE;
        }
        Optional<Mode> mode = Mode.parse(args[0]);
        if (mode.isEmpty()) {
            LOG.error("Unknown mode '{}'. Expected one of {}", args[0], Arrays.toString(Mode.values()));
            return EXIT_USAGE;
        }
        LOG.info("Starting in {} mode", mode.get());
        SidecarConfig config = SidecarConfig.fromEnvironment(System.getenv());
        Region region = Region.of(config.region());
        var http = UrlConnectionHttpClient.builder().socketTimeout(Duration.ofMinutes(2)).build();
        Clock clock = Clock.systemUTC();

        ObjectStore store = new S3ObjectStore(S3Client.builder().region(region).httpClient(http).build(), config.bucket());
        SnapshotStore snapshots = new SnapshotStore(store, config.serverName());
        Parameters params = new SsmParameters(SsmClient.builder().region(region).httpClient(http).build(), config.paramPrefix());
        Notifier notifier = config.alertTopicArn()
                .map(arn -> Notifier.sns(SnsClient.builder().region(region).httpClient(http).build(), arn))
                .orElse(Notifier.logOnly());
        HttpMojangApi mojang = new HttpMojangApi();

        return switch (mode.get()) {
            case RESTORE -> {
                ServiceControl service = config.clusterName().isPresent() && config.serviceName().isPresent()
                        ? ServiceControl.ecs(EcsClient.builder().region(region).httpClient(http).build(),
                                config.clusterName().get(), config.serviceName().get())
                        : () -> LOG.warn("CLUSTER_NAME/SERVICE_NAME not set; cannot turn the service off");
                yield new RestoreCommand(config, snapshots, params, new UuidResolver(store, config.serverName(), mojang),
                        service, notifier, clock).run();
            }
            case BACKUP -> {
                String password = config.rconPassword().orElseThrow(() -> new IllegalStateException("RCON_PASSWORD not set"));
                BackupService service = new BackupService(config,
                        () -> RconClient.connect(config.rconHost(), config.rconPort(), password, Duration.ofSeconds(5), Duration.ofSeconds(90)),
                        snapshots, params, notifier, new Metrics(config.serverName(), System.out, clock), clock);
                yield BackupRunner.run(service);
            }
            case UPDATE -> {
                UpdateCommand.Outcome outcome = new UpdateCommand(snapshots, params, mojang, notifier, clock,
                        config.versionPolicy(), config.imageJavaVersion()).run();
                LOG.info("Update check result: {}", outcome);
                yield outcome == UpdateCommand.Outcome.FAILED ? 1 : 0;
            }
        };
    }
}
