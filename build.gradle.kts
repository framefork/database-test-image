plugins {
    id("base")
    id("idea")
}

group = "org.framefork"

allprojects {
    group = rootProject.group
}

// Every test JVM, and every process it starts, gets a home of its own, so nothing a test runs can find the machine's Google credentials, its gcloud
// configuration or its Docker configuration. Docker is reached through DOCKER_HOST from the environment, or the default socket; the contexts in the real
// ~/.docker are not visible. user.home is set as well, because the JVM takes it from the password database, not from HOME.
allprojects {
    tasks.withType<Test>().configureEach {
        val home = layout.buildDirectory.dir("test-home/$name").get().asFile
        val gcloudConfig = home.resolve("no-gcloud-config")
        environment("HOME", home.absolutePath)
        environment("GOOGLE_APPLICATION_CREDENTIALS", home.resolve("no-google-credentials.json").absolutePath)
        environment("CLOUDSDK_CONFIG", gcloudConfig.absolutePath)
        environment.remove("DOCKER_CONFIG")
        jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Duser.home=${home.absolutePath}") })
        doFirst {
            home.deleteRecursively()
            check(gcloudConfig.mkdirs()) { "Cannot create $gcloudConfig" }
        }
    }
}
