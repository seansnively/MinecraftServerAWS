// Shared library: RCON client, S3 snapshot store, world archiver, Mojang client, AWS wrappers.
plugins {
    id("mc.java-conventions")
    `java-library`
    `java-test-fixtures` // in-memory fakes (object store, parameters, RCON, Mojang) shared with other modules' tests
}

dependencies {
    api(platform(libs.awssdk.bom))
    api(platform(libs.jackson.bom))
    api(libs.awssdk.s3)
    api(libs.awssdk.ssm)
    api(libs.awssdk.sns)
    api(libs.awssdk.ecs)
    api(libs.awssdk.urlconnection)
    api(libs.slf4j.api)
    api(libs.jackson.databind)
    implementation(libs.commons.compress)
    implementation(libs.jackson.yaml)
    implementation(libs.jackson.jsr310)

    testFixturesApi(platform(libs.jackson.bom))
    testFixturesApi(libs.jackson.databind)
    testImplementation(platform(libs.testcontainers.bom))
    testImplementation(libs.testcontainers.junit)
    testRuntimeOnly(libs.logback.classic)
}

// One HTTP client (URL connection) everywhere: smaller images and jars, no Netty/Apache.
configurations.all {
    exclude(group = "software.amazon.awssdk", module = "apache-client")
    exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
}
