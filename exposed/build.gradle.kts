plugins {
    id("shift.kotlin-library")
    id("shift.version-matrix")
}

dependencies {
    api(libs.exposed.core)
    api(libs.exposed.jdbc)
    api(project(":core"))
    testImplementation(libs.h2)
}
