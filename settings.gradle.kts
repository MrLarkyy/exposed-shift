pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    // Literal version: the settings plugins block cannot read the version catalog.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
    }
}

rootProject.name = "exposed-shift"

include("core", "exposed", "testing")

// Samples are never published and have no tests in the default test lane.
include("spring-boot-sample-migrations", "spring-boot-sample-app")
project(":spring-boot-sample-migrations").projectDir = file("samples/spring-boot/migrations")
project(":spring-boot-sample-app").projectDir = file("samples/spring-boot/app")
