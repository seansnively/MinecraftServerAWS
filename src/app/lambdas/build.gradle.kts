// Lambda functions (java25 runtime, arm64): schedule reconciler (and later the cost widget).
plugins {
    id("mc.java-conventions")
    id("com.gradleup.shadow")
}

dependencies {
    implementation(project(":common"))
    implementation(libs.lambda.core)
    implementation(libs.lambda.events)
    implementation(libs.awssdk.scheduler)
    implementation(libs.awssdk.sns)
    implementation(libs.awssdk.urlconnection)
    implementation(libs.jackson.databind)
    implementation(libs.jackson.yaml)
    runtimeOnly(libs.logback.classic)
}

// Lambdas use the lightweight URL-connection HTTP client only; drop the Apache and Netty clients
// the SDK pulls in by default (smaller jar, faster cold start).
configurations.runtimeClasspath {
    exclude(group = "software.amazon.awssdk", module = "apache-client")
    exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
}

tasks.shadowJar {
    // CDK picks this up via lambda.Code.fromAsset('../app/lambdas/build/libs/lambdas-all.jar').
    archiveFileName.set("lambdas-all.jar")
    duplicatesStrategy = DuplicatesStrategy.INCLUDE // let mergeServiceFiles() see every SPI file
    mergeServiceFiles()
}

tasks.assemble { dependsOn(tasks.shadowJar) }

// The checked-in seed schedule must always parse: copy it in as a test resource.
tasks.processTestResources {
    from("../../CDK/config/schedule.yaml") { rename { "seed-schedule.yaml" } }
}
