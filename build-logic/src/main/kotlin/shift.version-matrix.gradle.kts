import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.attributes.Attribute

plugins {
    id("shift.kotlin-library")
}

val libs = the<VersionCatalogsExtension>().named("libs")

val testRuntime = configurations.testRuntimeClasspath

tasks.test {
    systemProperty("exposedShift.expectedExposedVersion", libs.findVersion("exposed-lowest").get().requiredVersion)
}

listOf("current", "newest").forEach { entry ->
    val exposedVersion = libs.findVersion("exposed-$entry").get().requiredVersion
    val capitalized = entry.replaceFirstChar { it.uppercase() }

    val matrixClasspath = configurations.create("exposed${capitalized}TestRuntimeClasspath") {
        description = "Test runtime classpath with Exposed $exposedVersion."
        isCanBeResolved = true
        isCanBeConsumed = false
        extendsFrom(configurations.testImplementation.get(), configurations.testRuntimeOnly.get())
        testRuntime.get().attributes.keySet().forEach { key ->
            @Suppress("UNCHECKED_CAST")
            val attribute = key as Attribute<Any>
            attributes.attribute(attribute, testRuntime.get().attributes.getAttribute(attribute)!!)
        }
        resolutionStrategy.eachDependency {
            if (requested.group == "org.jetbrains.exposed") {
                useVersion(exposedVersion)
            }
        }
    }

    tasks.register<Test>("test$capitalized") {
        group = "verification"
        description = "Runs the unit tests against Exposed $exposedVersion."
        testClassesDirs = sourceSets.test.get().output.classesDirs
        classpath = sourceSets.test.get().output + sourceSets.main.get().output + matrixClasspath
        systemProperty("exposedShift.expectedExposedVersion", exposedVersion)
        useJUnitPlatform {
            excludeTags("integration", "benchmark")
        }
    }
}
