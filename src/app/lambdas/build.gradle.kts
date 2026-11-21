// Lambda functions (java25 runtime, arm64): schedule reconciler and EIP attacher.
plugins {
    id("mc.java-conventions")
    id("com.gradleup.shadow")
}

dependencies {
    implementation(project(":common"))
    implementation(libs.lambda.core)
    implementation(libs.lambda.events)
    implementation(libs.awssdk.scheduler)
    implementation(libs.awssdk.ec2)
    implementation(libs.awssdk.autoscaling)
    implementation(libs.awssdk.sns)
    implementation(libs.jackson.yaml)
    runtimeOnly(libs.logback.classic)
}

tasks.shadowJar {
    // CDK picks this up via lambda.Code.fromAsset('../app/lambdas/build/libs/lambdas-all.jar').
    archiveFileName.set("lambdas-all.jar")
    duplicatesStrategy = DuplicatesStrategy.INCLUDE // let mergeServiceFiles() see every SPI file
    mergeServiceFiles()
}

tasks.assemble { dependsOn(tasks.shadowJar) }
