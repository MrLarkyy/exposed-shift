import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    id("org.jetbrains.kotlin.jvm")
    // binary-compatibility-validator 0.18.x calls Configuration.setVisible, which Gradle 9.9 reports as deprecated.
    id("org.jetbrains.kotlinx.binary-compatibility-validator")
    id("shift.ktlint")
    id("shift.publishing")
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

dependencies {
    testImplementation(kotlin("test"))
    testImplementation(platform(libs.findLibrary("junit-bom").get()))
    testImplementation(libs.findLibrary("junit-jupiter").get())
    testRuntimeOnly(libs.findLibrary("junit-platform-launcher").get())
}

val testJdk = providers.gradleProperty("testJdk")
val expectedJdk = testJdk.orElse(version("jdk"))
val requireDocker =
    providers
        .gradleProperty("requireDocker")
        .orElse(providers.environmentVariable("CI").map { (it == "true").toString() })
        .orElse("false")
        .map { value ->
            check(value == "true" || value == "false") {
                "Gradle property requireDocker must be true or false but was '$value'"
            }
            value
        }

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    systemProperty("exposedShift.expectedJdk", expectedJdk.get())
    systemProperty("exposedShift.requireDocker", requireDocker.get())
    if (testJdk.isPresent) {
        javaLauncher =
            javaToolchains.launcherFor {
                languageVersion = JavaLanguageVersion.of(testJdk.get().toInt())
            }
    }
}

tasks.test {
    useJUnitPlatform {
        excludeTags("integration", "benchmark")
    }
}

val testSourceSet = sourceSets.test.get()

tasks.register<Test>("integrationTest") {
    group = "verification"
    description = "Runs the tests tagged integration (databases in containers)."
    testClassesDirs = testSourceSet.output.classesDirs
    classpath = testSourceSet.runtimeClasspath
    useJUnitPlatform {
        includeTags("integration")
    }
    failOnNoDiscoveredTests = false
    doNotTrackState("integration tests depend on Docker, which Gradle does not track")
}

tasks.register<Test>("benchmarkTest") {
    group = "verification"
    description = "Runs the tests tagged benchmark."
    testClassesDirs = testSourceSet.output.classesDirs
    classpath = testSourceSet.runtimeClasspath
    useJUnitPlatform {
        includeTags("benchmark")
    }
    failOnNoDiscoveredTests = false
}
