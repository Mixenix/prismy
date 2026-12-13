pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
        google()
        maven("https://jitpack.io")
    }
}

rootProject.name = "prismy"

include(
    ":core-platform",
    ":core-vpn",
    ":core-music",
    ":core-lyrics",
    ":core-audio",
    ":core-storage",
    ":core-linux",
    ":app-desktop",
    ":cli",
)
