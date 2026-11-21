// Shared build settings for every Java module: Java 25 toolchain, JUnit 6, strict compiler warnings.
plugins {
    java
}

val libs = the<VersionCatalogsExtension>().named("libs")

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

dependencies {
    "testImplementation"(platform(libs.findLibrary("junit-bom").get()))
    "testImplementation"(libs.findLibrary("junit-jupiter").get())
    "testImplementation"(libs.findLibrary("assertj").get())
    "testImplementation"(libs.findLibrary("mockito").get())
    "testImplementation"(libs.findLibrary("mockito-junit").get())
    "testRuntimeOnly"(libs.findLibrary("junit-launcher").get())
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Xlint:-serial", "-Xlint:-processing", "-Werror"))
}

tasks.named<Test>("test") {
    useJUnitPlatform {
        // Integration tests need Docker (Colima); run them with `./gradlew integrationTest`.
        excludeTags("integration")
    }
}

tasks.withType<Test>().configureEach {
    // Mockito's inline mock maker attaches an agent; make that explicit to silence JDK warnings.
    jvmArgs("-XX:+EnableDynamicAgentLoading")
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.register<Test>("integrationTest") {
    description = "Runs tests tagged @Tag(\"integration\") (requires Docker)."
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform { includeTags("integration") }
    shouldRunAfter(tasks.named("test"))
    // Colima: point Testcontainers at its Docker socket (Docker Desktop works without this).
    val colimaSocket = file("${System.getProperty("user.home")}/.colima/default/docker.sock")
    if (colimaSocket.exists() && System.getenv("DOCKER_HOST") == null) {
        environment("DOCKER_HOST", "unix://${colimaSocket.absolutePath}")
        environment("TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE", "/var/run/docker.sock")
    }
    testLogging { events("passed", "failed", "skipped") }
}
