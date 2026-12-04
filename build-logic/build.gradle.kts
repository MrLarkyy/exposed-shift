plugins {
    `kotlin-dsl`
    alias(libs.plugins.ktlint)
}

val ktlintVersions = libs.versions.ktlint
val ktlintVersion = ktlintVersions.asProvider().get()

ktlint {
    version = ktlintVersion
}

dependencies {
    implementation(libs.kotlin.gradle.plugin)
    implementation(libs.bcv.gradle.plugin)
    implementation(libs.ktlint.gradle.plugin)

    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}
