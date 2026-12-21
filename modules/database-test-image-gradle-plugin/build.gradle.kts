plugins {
    // The build conventions have no convention for publishing a Gradle plugin, so the POM block and the staging repository are set here. The
    //  library-published convention cannot publish one: java-gradle-plugin adds its own pluginMaven and marker publications, and the convention sets
    //  no POM on the markers, which Maven Central requires.
    id("org.framefork.build.library-internal")
    `java-gradle-plugin`
    `maven-publish`
}

project.description = "The Gradle plugin of database-test-image: builds container images of databases for tests from a databaseTestImages block"

dependencies {
    // Only the module's own jar, for the configuration records that the tasks hand to the worker; the module's dependencies, schema-dump and its Gson,
    // and the drivers stay off the consumer's build script class path. The work action runs in an isolated class loader with the module, its dependencies
    // and the JDBC drivers, resolved per build (databaseTestImage*Classpath).
    implementation(project(":database-test-image")) {
        isTransitive = false
    }

    // The type of ImageSpec.getManifest(). The library brings no JSON library of its own.
    api(project(":database-test-image-manifest"))
    // On purpose on the build script class path: the JSON library the manifest library reads with there.
    implementation(libs.gson)

    testImplementation(project(":database-test-image"))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

gradlePlugin {
    plugins {
        register("databaseTestImage") {
            id = "org.framefork.database-test-image"
            implementationClass = "org.framefork.database.test.image.gradle.DatabaseTestImagePlugin"
            displayName = "Database Test Image"
            description = project.description
        }
    }
}

java {
    withJavadocJar()
    withSourcesJar()
}

// The versions the plugin adds to the worker classpath by default: its own (for the core module) and the drivers it is tested with.
val pluginProperties = tasks.register<WriteProperties>("generatePluginProperties") {
    destinationFile = layout.buildDirectory.file("generated/plugin-properties/org/framefork/database/test/image/gradle/database-test-image-plugin.properties")
    property("version", project.version.toString())
    property("mysqlConnectorVersion", libs.versions.mysql.connector.j.get())
    property("postgresqlVersion", libs.versions.postgresql.get())
    property("cloudSqlConnectorVersion", libs.versions.cloud.sql.connector.get())
}

sourceSets.main {
    resources.srcDir(pluginProperties.map { layout.buildDirectory.dir("generated/plugin-properties").get() })
}

tasks.validatePlugins {
    enableStricterValidation = true
}

tasks.jar {
    manifest {
        attributes("Automatic-Module-Name" to "org.framefork.database.test.image.gradle")
    }
}

publishing {
    // java-gradle-plugin publishes the pluginMaven publication and one marker per plugin id; Maven Central needs the full POM on each of them.
    publications.withType<MavenPublication>().configureEach {
        pom {
            name = "${project.group}:${project.name}"
            description = project.description
            url = "https://github.com/framefork/database-test-image"
            inceptionYear = "2026"
            licenses {
                license {
                    name = "Apache-2.0"
                    url = "https://spdx.org/licenses/Apache-2.0.html"
                }
            }
            organization {
                name = "Framefork"
                url = "https://github.com/framefork"
            }
            developers {
                developer {
                    id = "fprochazka"
                    name = "Filip Procházka"
                    email = "mr@fprochazka.cz"
                    url = "https://filip-prochazka.com/"
                }
            }
            scm {
                connection = "scm:git:https://github.com/framefork/database-test-image.git"
                developerConnection = "scm:git:ssh://github.com/framefork/database-test-image.git"
                url = "https://github.com/framefork/database-test-image"
            }
            issueManagement {
                system = "GitHub"
                url = "https://github.com/framefork/database-test-image/issues"
            }
        }
    }

    repositories {
        maven {
            name = "staging"
            url = uri(rootProject.layout.buildDirectory.dir("staging-deploy"))
        }
        // The hermetic repository the TestKit suite resolves the plugin marker from (testing/testing-database-test-image-gradle-plugin).
        maven {
            name = "testkit"
            // In the TestKit module's build directory, not the root project's, whose clean would race with the publishing in a `clean build`.
            url = uri(rootProject.layout.projectDirectory.dir("testing/testing-database-test-image-gradle-plugin/build/testkit-repository"))
        }
    }
}

// The TestKit module's clean deletes the repository; in a `clean build` it runs first. Matched by name: when configureEach runs, the task's
// repository may not be set yet.
tasks.withType<PublishToMavenRepository>().matching { it.name.endsWith("ToTestkitRepository") }.configureEach {
    mustRunAfter(":testing-database-test-image-gradle-plugin:clean")
}
