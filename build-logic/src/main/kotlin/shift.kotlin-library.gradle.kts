import org.gradle.api.artifacts.VersionCatalogsExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlinx.binary-compatibility-validator")
    id("org.jlleitschuh.gradle.ktlint")
}

val libs = the<VersionCatalogsExtension>().named("libs")

fun version(alias: String): String = libs.findVersion(alias).get().requiredVersion

val kotlinApi = KotlinVersion.fromVersion(version("kotlin-api"))

kotlin {
    explicitApi()
    jvmToolchain(version("jdk").toInt())
    coreLibrariesVersion = version("kotlin-stdlib-lowest")
    compilerOptions {
        apiVersion = kotlinApi
        languageVersion = kotlinApi
        jvmTarget = JvmTarget.JVM_17
    }
}

base.archivesName = "exposed-shift-${project.name}"

ktlint {
    version = version("ktlint")
}

dependencies {
    testImplementation(kotlin("test"))
    testImplementation(platform(libs.findLibrary("junit-bom").get()))
    testImplementation(libs.findLibrary("junit-jupiter").get())
    testRuntimeOnly(libs.findLibrary("junit-platform-launcher").get())
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

tasks.test {
    useJUnitPlatform {
        excludeTags("integration", "benchmark")
    }
}

tasks.register<Test>("integrationTest") {
    group = "verification"
    description = "Runs the tests tagged integration (databases in containers)."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform {
        includeTags("integration")
    }
    failOnNoDiscoveredTests = false
}

tasks.register<Test>("benchmarkTest") {
    group = "verification"
    description = "Runs the tests tagged benchmark."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform {
        includeTags("benchmark")
    }
    failOnNoDiscoveredTests = false
}
