plugins {
    id("org.framefork.build.library-internal")
}

// The plugin and the module, published into a Maven repository in this module's build directory, which the builds under test resolve the plugin
// marker and the worker's module from, as a consumer resolves them from Maven Central. Never ~/.m2, so the suite is hermetic. The published modules
// name the same directory, and order their publishing after this module's clean.
val testkitRepository = layout.buildDirectory.dir("testkit-repository")
val publishedProjects = listOf(":database-test-image", ":database-test-image-manifest", ":database-test-image-gradle-plugin")

// The jars of the published projects, as an input of the test task, so a change to any of them reruns the suite.
val pluginUnderTest = configurations.dependencyScope("pluginUnderTest")
val pluginUnderTestJars = configurations.resolvable("pluginUnderTestJars") {
    extendsFrom(pluginUnderTest.get())
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
    }
}

dependencies {
    publishedProjects.forEach { "pluginUnderTest"(project(it)) }

    testImplementation(gradleTestKit())
    // Only for the Flyway checksums of the invented migration histories.
    testImplementation(project(":database-test-image"))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    // The tests start the invented production databases, which the builds under test then read by URL.
    testImplementation(libs.testcontainers.mysql)
    testImplementation(libs.testcontainers.postgresql)
    testRuntimeOnly(libs.mysql.connector.j)
    testRuntimeOnly(libs.postgresql)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    publishedProjects.forEach { dependsOn("$it:publishAllPublicationsToTestkitRepository") }
    inputs.files(pluginUnderTestJars).withNormalizer(ClasspathNormalizer::class).withPropertyName("pluginUnderTestJars")

    val repository = testkitRepository.get().asFile.absolutePath
    val testKitDir = layout.buildDirectory.dir("testkit").get().asFile.absolutePath
    val pluginVersion = project.version.toString()
    // The running Gradle, which the exit code tests start as a process.
    val gradleHome = gradle.gradleHomeDir!!.absolutePath
    val junitVersion = libs.versions.junit.jupiter.get()
    val jacksonVersion = libs.versions.jackson2.get()
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf(
            "-Dtestkit.repository=$repository",
            "-Dtestkit.dir=$testKitDir",
            "-Dtestkit.pluginVersion=$pluginVersion",
            "-Dtestkit.gradleHome=$gradleHome",
            // For the consumer tests that read the manifest with the library.
            "-Dtestkit.junitVersion=$junitVersion",
            "-Dtestkit.jacksonVersion=$jacksonVersion",
        )
    })
    // Each build under test runs in a TestKit daemon of its own, and several start a database container.
    maxHeapSize = "512m"
}
