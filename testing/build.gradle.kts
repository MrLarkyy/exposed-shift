plugins {
    id("shift.kotlin-library")
    id("shift.version-matrix")
}

dependencies {
    api(project(":exposed"))
    implementation(libs.exposed.migration.jdbc)
    testImplementation(libs.h2)
    testImplementation(libs.sqlite.jdbc)
}

// The README example test reads README.md, so an edit to it must rerun the tests.
tasks.withType<Test>().configureEach {
    inputs
        .file(rootProject.file("README.md"))
        .withPropertyName("readme")
        .optional()
}
