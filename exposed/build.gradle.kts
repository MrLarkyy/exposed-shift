plugins {
    id("shift.kotlin-library")
    id("shift.version-matrix")
}

dependencies {
    api(project(":core"))
    api(libs.exposed.core)
    api(libs.exposed.jdbc)
    testImplementation(libs.h2)
}
