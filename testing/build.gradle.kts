plugins {
    id("shift.kotlin-library")
    id("shift.version-matrix")
    id("shift.integration-databases")
}

description = "Test helpers for exposed-shift, including the schema drift test."

dependencies {
    api(project(":exposed"))
    implementation(libs.exposed.migration.jdbc)
    testImplementation(testFixtures(project(":exposed")))
    testImplementation(libs.h2)
    testImplementation(libs.sqlite.jdbc)
}

// The README example test reads README.md, docs/ and the test sources that hold the example regions, so an edit to
// one must rerun the tests.
tasks.withType<Test>().configureEach {
    inputs
        .files(fileTree("src/test/kotlin"))
        .withPropertyName("testingTestSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs
        .file(rootProject.file("README.md"))
        .withPropertyName("readme")
        .optional()
    inputs
        .files(rootProject.file("CHANGELOG.md"), rootProject.file("CONTRIBUTING.md"))
        .withPropertyName("publicDocuments")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs
        .files(
            rootProject.file("CODE_OF_CONDUCT.md"),
            rootProject.file("SECURITY.md"),
            rootProject.file(".github/PULL_REQUEST_TEMPLATE.md"),
        ).withPropertyName("communityFiles")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs
        .files(rootProject.fileTree(".github/ISSUE_TEMPLATE"))
        .withPropertyName("issueTemplates")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs
        .files(
            rootProject.fileTree("core/src/main/kotlin"),
            rootProject.fileTree("exposed/src/main/kotlin"),
            rootProject.fileTree("testing/src/main/kotlin"),
        ).withPropertyName("mainSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs
        .files(rootProject.fileTree("docs"))
        .withPropertyName("docs")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs
        .files(rootProject.fileTree(".github/workflows"))
        .withPropertyName("workflows")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs
        .files(rootProject.file("core/src/jmh/budgets.json"), rootProject.file("exposed/src/jmh/budgets.json"))
        .withPropertyName("benchmarkBudgets")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs
        .files(rootProject.fileTree("exposed/src/test/kotlin"))
        .withPropertyName("exposedTestSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
