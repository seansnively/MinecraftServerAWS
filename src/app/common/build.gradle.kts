// Shared library: RCON client, S3 snapshot store, Mojang client, config, metrics.
plugins {
    id("mc.java-conventions")
    `java-library`
}

dependencies {
    api(platform(libs.awssdk.bom))
    api(platform(libs.jackson.bom))
    api(libs.awssdk.s3)
    api(libs.awssdk.ssm)
    api(libs.slf4j.api)
    implementation(libs.awssdk.urlconnection)
    implementation(libs.commons.compress)
    implementation(libs.jackson.databind)
    implementation(libs.jackson.yaml)
    implementation(libs.jackson.jsr310)

    testImplementation(platform(libs.testcontainers.bom))
    testImplementation(libs.testcontainers.junit)
    testRuntimeOnly(libs.logback.classic)
}
