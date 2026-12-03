import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.attributes.Attribute

plugins {
    id("shift.kotlin-library")
}

val libs = the<VersionCatalogsExtension>().named("libs")

val testRuntime = configurations.testRuntimeClasspath
val testOutput = sourceSets.test.get().output
val mainOutput = sourceSets.main.get().output

tasks.test {
    systemProperty("exposedShift.expectedExposedVersion", libs.findVersion("exposed-lowest").get().requiredVersion)
}

tasks.named<Test>("integrationTest") {
    systemProperty("exposedShift.expectedExposedVersion", libs.findVersion("exposed-lowest").get().requiredVersion)
}

fun registerExposedLanes(
    entry: String,
    exposedVersion: String,
) {
    val capitalized = entry.replaceFirstChar { it.uppercase() }

    val matrixClasspath =
        configurations.create("exposed${capitalized}TestRuntimeClasspath") {
            description = "Test runtime classpath with Exposed $exposedVersion."
            isCanBeResolved = true
            isCanBeConsumed = false
            extendsFrom(configurations.testImplementation.get(), configurations.testRuntimeOnly.get())
            testRuntime.get().attributes.keySet().forEach { key ->
                @Suppress("UNCHECKED_CAST")
                val attribute = key as Attribute<Any>
                val value =
                    checkNotNull(testRuntime.get().attributes.getAttribute(attribute)) {
                        "testRuntimeClasspath has no value for attribute ${attribute.name}"
                    }
                attributes.attribute(attribute, value)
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
        testClassesDirs = testOutput.classesDirs
        classpath = testOutput + mainOutput + matrixClasspath
        systemProperty("exposedShift.expectedExposedVersion", exposedVersion)
        useJUnitPlatform {
            excludeTags("integration", "benchmark")
        }
    }

    tasks.register<Test>("integrationTest$capitalized") {
        group = "verification"
        description = "Runs the tests tagged integration against Exposed $exposedVersion."
        testClassesDirs = testOutput.classesDirs
        classpath = testOutput + mainOutput + matrixClasspath
        systemProperty("exposedShift.expectedExposedVersion", exposedVersion)
        useJUnitPlatform {
            includeTags("integration")
        }
        failOnNoDiscoveredTests = false
        doNotTrackState("integration tests depend on Docker, which Gradle does not track")
    }
}

listOf("current", "newest").forEach { entry ->
    registerExposedLanes(entry, libs.findVersion("exposed-$entry").get().requiredVersion)
}

providers.gradleProperty("exposedCandidate").orNull?.let { candidate ->
    require(Regex("""1\.\d+\.\d+""").matches(candidate)) {
        "exposedCandidate must be an Exposed 1.x release such as 1.7.0, got '$candidate'"
    }
    registerExposedLanes("candidate", candidate)
}
