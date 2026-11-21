// Container app with three modes: restore (init container), backup (sidecar), update (pre-open Fargate task).
plugins {
    id("mc.java-conventions")
    id("com.gradleup.shadow")
}

dependencies {
    implementation(project(":common"))
    runtimeOnly(libs.logback.classic)
    testImplementation(testFixtures(project(":common")))
}

configurations.all {
    exclude(group = "software.amazon.awssdk", module = "apache-client")
    exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
}

tasks.shadowJar {
    // Fat jar copied into the image by sidecar/Dockerfile. ("-all" avoids clashing with the plain jar.)
    archiveFileName.set("sidecar-all.jar")
    manifest { attributes["Main-Class"] = "com.minecraftaws.sidecar.Main" }
    duplicatesStrategy = DuplicatesStrategy.INCLUDE // let mergeServiceFiles() see every SPI file
    mergeServiceFiles()
}

tasks.assemble { dependsOn(tasks.shadowJar) }
