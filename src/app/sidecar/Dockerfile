# Java 25 sidecar image (restore | backup | update), built for linux/arm64 by CDK (DockerImageAsset).
# Build context: src/app. The first stage compiles with the Gradle wrapper, so `cdk deploy` needs only Docker.

FROM amazoncorretto:25-al2023 AS build
RUN dnf install -y findutils tar gzip && dnf clean all
WORKDIR /src
# Wrapper + build scripts first, so the dependency layer is cached between code changes.
COPY gradlew settings.gradle.kts gradle.properties ./
COPY gradle gradle
COPY buildSrc buildSrc
COPY common/build.gradle.kts common/
COPY sidecar/build.gradle.kts sidecar/
COPY lambdas/build.gradle.kts lambdas/
RUN ./gradlew --no-daemon -q :sidecar:dependencies > /dev/null
COPY common common
COPY sidecar sidecar
RUN ./gradlew --no-daemon -q :sidecar:shadowJar -x test

FROM amazoncorretto:25-al2023-headless
# `sync` (coreutils) is used before snapshots; shadow-utils for the non-root user.
RUN dnf install -y coreutils-single shadow-utils && dnf clean all \
 && groupadd --gid 1000 minecraft && useradd --uid 1000 --gid 1000 --no-create-home minecraft
COPY --from=build /src/sidecar/build/libs/sidecar-all.jar /opt/sidecar/sidecar.jar
# Same UID/GID as itzg/minecraft-server so files in /data keep their ownership.
USER 1000:1000
# exec-form ENTRYPOINT: the JVM is PID 1 and receives SIGTERM directly from ECS.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-XX:+ExitOnOutOfMemoryError", "-jar", "/opt/sidecar/sidecar.jar"]
CMD ["backup"]
