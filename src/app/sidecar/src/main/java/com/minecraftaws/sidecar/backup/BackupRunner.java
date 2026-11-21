package com.minecraftaws.sidecar.backup;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Runs {@link BackupService#tick()} every minute until SIGTERM, then runs the final snapshot and exits. */
public final class BackupRunner {

    private static final Logger LOG = LoggerFactory.getLogger(BackupRunner.class);

    private BackupRunner() {}

    public static int run(BackupService service) throws InterruptedException {
        ScheduledExecutorService loop = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "backup-loop");
            t.setDaemon(true);
            return t;
        });
        CountDownLatch done = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            LOG.info("SIGTERM received");
            loop.shutdown();
            try {
                loop.awaitTermination(60, TimeUnit.SECONDS); // let an in-flight snapshot finish
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            service.shutdown();
            done.countDown();
        }, "shutdown"));
        loop.scheduleWithFixedDelay(service::tick, 1, 1, TimeUnit.MINUTES);
        LOG.info("Backup sidecar running");
        done.await();
        return 0;
    }
}
