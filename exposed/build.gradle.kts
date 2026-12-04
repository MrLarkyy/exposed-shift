import org.gradle.api.component.AdhocComponentWithVariants

plugins {
    `java-test-fixtures`
    id("shift.kotlin-library")
    id("shift.version-matrix")
    id("shift.integration-databases")
    alias(libs.plugins.jmh)
}

description = "Migration runner and history table for JetBrains Exposed (JDBC)."

dependencies {
    api(project(":core"))
    api(libs.exposed.core)
    api(libs.exposed.jdbc)
    testImplementation(libs.h2)
    testImplementation(libs.sqlite.jdbc)
    jmh(libs.h2)
    jmh(libs.sqlite.jdbc)
}

jmh {
    jmhVersion = libs.versions.jmh.asProvider()
    resultFormat = "JSON"
    resultsFile = layout.buildDirectory.file("reports/jmh/results.json")
    humanOutputFile = layout.buildDirectory.file("reports/jmh/human.txt")
    profilers = listOf("gc")
    providers.gradleProperty("jmhIncludes").orNull?.let { includes = listOf(it) }
    fork = 1
    warmupIterations = 3
    warmup = "1s"
    iterations = 5
    timeOnIteration = "1s"
}

dependencies {
    testFixturesApi(platform(libs.junit.bom))
    testFixturesApi(libs.junit.jupiter.api)
    testFixturesApi(platform(libs.testcontainers.bom))
    testFixturesApi(libs.testcontainers.postgresql)
    testFixturesApi(libs.testcontainers.mysql)
    testFixturesApi(libs.testcontainers.mariadb)
    testFixturesRuntimeOnly(libs.postgresql)
    testFixturesRuntimeOnly(libs.mysql.connector.j)
    testFixturesRuntimeOnly(libs.mariadb.java.client)
    testFixturesRuntimeOnly(libs.sqlite.jdbc)
    testFixturesRuntimeOnly(libs.h2)
}

val javaComponent = components["java"] as AdhocComponentWithVariants
javaComponent.withVariantsFromConfiguration(configurations["testFixturesApiElements"]) { skip() }
javaComponent.withVariantsFromConfiguration(configurations["testFixturesRuntimeElements"]) { skip() }
