import org.gradle.api.component.AdhocComponentWithVariants

plugins {
    `java-test-fixtures`
    id("shift.kotlin-library")
    id("shift.version-matrix")
    id("shift.integration-databases")
}

dependencies {
    api(project(":core"))
    api(libs.exposed.core)
    api(libs.exposed.jdbc)
    testImplementation(libs.h2)
    testImplementation(libs.sqlite.jdbc)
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

// The README example test reads README.md, so an edit to it must rerun the tests.
tasks.withType<Test>().configureEach {
    inputs
        .file(rootProject.file("README.md"))
        .withPropertyName("readme")
        .optional()
}

val javaComponent = components["java"] as AdhocComponentWithVariants
javaComponent.withVariantsFromConfiguration(configurations["testFixturesApiElements"]) { skip() }
javaComponent.withVariantsFromConfiguration(configurations["testFixturesRuntimeElements"]) { skip() }
