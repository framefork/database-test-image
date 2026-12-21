plugins {
    id("org.framefork.build.library-published")
}

dependencies {
    // The reader parses with the first of these it finds on the class path at run time, so none of them is a dependency of the published module.
    compileOnly(libs.jackson2.databind)
    compileOnly(libs.jackson3.databind)
    compileOnly(libs.gson)

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

project.description = "Reads the manifest database-test-image.json that database-test-image writes next to each test image, in build logic and in tests"

// The same cases from src/parserTest run once per JSON library, each suite with only that library on its runtime class path, and once with none.
val parserSuites = mapOf(
    "testJackson2" to libs.jackson2.databind,
    "testJackson3" to libs.jackson3.databind,
    "testGson" to libs.gson,
    "testWithoutJsonLibrary" to null,
)

testing {
    suites {
        parserSuites.forEach { (suiteName, library) ->
            val suite = register<JvmTestSuite>(suiteName) {
                useJUnitJupiter(libs.versions.junit.jupiter)
                sources {
                    java {
                        setSrcDirs(listOf("src/parserTest/java"))
                    }
                }
                dependencies {
                    implementation(project())
                    implementation(libs.assertj.core)
                    if (library != null) {
                        runtimeOnly(library)
                    }
                }
                targets.configureEach {
                    testTask.configure {
                        val backend = suiteName.removePrefix("test").lowercase()
                        systemProperty("manifest.expectedBackend", backend)
                        filter {
                            if (library == null) {
                                includeTestsMatching("*.WithoutJsonLibraryTest")
                            } else {
                                excludeTestsMatching("*.WithoutJsonLibraryTest")
                            }
                        }
                    }
                }
            }
            tasks.check {
                dependsOn(suite)
            }
        }
    }
}

publishing {
    publications.withType<MavenPublication>().configureEach {
        pom {
            inceptionYear = "2026"
        }
    }
    repositories {
        // The hermetic repository the TestKit suite resolves the plugin's class path from (testing/testing-database-test-image-gradle-plugin).
        maven {
            name = "testkit"
            url = uri(rootProject.layout.projectDirectory.dir("testing/testing-database-test-image-gradle-plugin/build/testkit-repository"))
        }
    }
}

tasks.withType<PublishToMavenRepository>().matching { it.name.endsWith("ToTestkitRepository") }.configureEach {
    mustRunAfter(":testing-database-test-image-gradle-plugin:clean")
}
