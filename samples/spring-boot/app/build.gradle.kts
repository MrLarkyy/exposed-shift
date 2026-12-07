import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.process.CommandLineArgumentProvider

plugins {
    id("org.jetbrains.kotlin.jvm")
    alias(libs.plugins.spring.boot)
    id("shift.ktlint")
}

description = "Sample that runs the migrations from a Spring Boot executable jar; used by the integration test, never published."

kotlin {
    jvmToolchain(
        libs.versions.jdk
            .get()
            .toInt(),
    )
}

dependencies {
    implementation(project(":exposed"))
    implementation(project(":spring-boot-sample-migrations"))
    runtimeOnly(libs.h2)

    testImplementation(kotlin("test"))
    testImplementation(project(":core"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

springBoot {
    mainClass = "sample.BootSampleKt"
}

tasks.test {
    useJUnitPlatform {
        excludeTags("integration")
    }
    failOnNoDiscoveredTests = false
}

val testJdk = providers.gradleProperty("testJdk")
val firstMigration =
    project(":spring-boot-sample-migrations")
        .layout.projectDirectory
        .file("src/main/resources/db/migration/V1__create_greeting.sql")

class SampleArguments(
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) val bootJar: Provider<RegularFile>,
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) val migration: RegularFile,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> =
        listOf(
            "-DexposedShift.sample.bootJar=${bootJar.get().asFile.absolutePath}",
            "-DexposedShift.sample.migration=${migration.asFile.absolutePath}",
        )
}

tasks.register<Test>("integrationTest") {
    group = "verification"
    description = "Runs the Spring Boot executable jar of the sample with java -jar and checks the migrations it applies."
    val testSourceSet = sourceSets.test.get()
    testClassesDirs = testSourceSet.output.classesDirs
    classpath = testSourceSet.runtimeClasspath
    useJUnitPlatform {
        includeTags("integration")
    }
    dependsOn(tasks.bootJar)
    jvmArgumentProviders += SampleArguments(tasks.bootJar.flatMap { it.archiveFile }, firstMigration)
    if (testJdk.isPresent) {
        javaLauncher =
            javaToolchains.launcherFor {
                languageVersion = JavaLanguageVersion.of(testJdk.get().toInt())
            }
    }
}
