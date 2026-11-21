# Java 25 sidecar image (restore | backup | update). Built for linux/arm64 by CDK (DockerImageAsset).
# Build context: src/app. Run `./gradlew :sidecar:shadowJar` first (the CDK build does this).
FROM amazoncorretto:25-al2023-headless

# tar/gzip are not needed (Commons Compress), but `sync` (coreutils) is used before snapshots.
RUN dnf install -y coreutils-single shadow-utils && dnf clean all \
 && groupadd --gid 1000 minecraft && useradd --uid 1000 --gid 1000 --no-create-home minecraft

COPY sidecar/build/libs/sidecar-all.jar /opt/sidecar/sidecar.jar

# Same UID/GID as itzg/minecraft-server so files in /data keep their ownership.
USER 1000:1000

# exec-form ENTRYPOINT: the JVM is PID 1 and receives SIGTERM directly from ECS.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-XX:+ExitOnOutOfMemoryError", "-jar", "/opt/sidecar/sidecar.jar"]
CMD ["backup"]
