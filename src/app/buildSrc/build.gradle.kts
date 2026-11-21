plugins {
    `kotlin-dsl`
}

dependencies {
    // Lets convention plugins apply Shadow by id.
    implementation("com.gradleup.shadow:shadow-gradle-plugin:${libs.versions.shadow.get()}")
}
