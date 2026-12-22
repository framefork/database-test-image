plugins {
    id("org.framefork.build.library-published")
}

dependencies {
    implementation(libs.schema.dump)
    implementation(libs.gson)

    // Reads back every manifest the tests write, so the writer and the reader cannot drift apart.
    testImplementation(project(":database-test-image-manifest"))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    // Only to compare our checksum with Flyway's own; the module never calls Flyway.
    testImplementation(libs.flyway.core)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// The library's version, which every build records in the marker of the working directory, so validate can tell a library upgrade from a hand edit.
val versionProperties = tasks.register<WriteProperties>("generateVersionProperties") {
    destinationFile = layout.buildDirectory.file("generated/version-properties/org/framefork/database/test/image/internal/image/database-test-image.properties")
    property("version", project.version.toString())
}

sourceSets.main {
    resources.srcDir(versionProperties.map { layout.buildDirectory.dir("generated/version-properties").get() })
}

project.description = "Build a container image of a MySQL or PostgreSQL database that holds the production schema, its migration history and selected reference rows, for tests"

publishing {
    publications.withType<MavenPublication>().configureEach {
        pom {
            inceptionYear = "2026"
        }
    }
    repositories {
        // The hermetic repository the TestKit suite resolves the plugin's worker class path from (testing/testing-database-test-image-gradle-plugin).
        maven {
            name = "testkit"
            url = uri(rootProject.layout.projectDirectory.dir("testing/testing-database-test-image-gradle-plugin/build/testkit-repository"))
        }
    }
}

tasks.withType<PublishToMavenRepository>().matching { it.name.endsWith("ToTestkitRepository") }.configureEach {
    mustRunAfter(":testing-database-test-image-gradle-plugin:clean")
}
