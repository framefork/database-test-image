plugins {
    id("org.framefork.build.library-internal")
}

dependencies {
    testImplementation(project(":database-test-image"))
    testImplementation(project(":database-test-image-manifest"))
    testImplementation(libs.schema.dump)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.gson)
    testRuntimeOnly(libs.postgresql)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
