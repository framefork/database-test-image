plugins {
    id("org.framefork.build.library-internal")
}

dependencies {
    testImplementation(project(":database-test-image"))
    testImplementation(libs.schema.dump)
    testImplementation(libs.testcontainers.mysql)
    testRuntimeOnly(libs.mysql.connector.j)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
