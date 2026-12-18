plugins {
    id("org.framefork.build.library-published")
}

dependencies {
    implementation(libs.schema.dump)

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

project.description = "Build a container image of a MySQL or PostgreSQL database that holds the production schema, its migration history and selected reference rows, for tests"
