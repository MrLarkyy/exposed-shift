import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.attributes.Attribute

plugins {
    id("shift.kotlin-library")
}

val libs = the<VersionCatalogsExtension>().named("libs")

val testRuntime = configurations.testRuntimeClasspath
val testOutput = sourceSets.test.get().output
val mainOutput = sourceSets.main.get().output

fun catalogVersion(key: String): String = libs.findVersion(key).get().requiredVersion

val newestH2 = catalogVersion("db-h2-newest")
val newestSqliteJdbc = catalogVersion("db-sqlite-jdbc-newest")

tasks.test {
    systemProperty("exposedShift.expectedExposedVersion", catalogVersion("exposed-lowest"))
    systemProperty("exposedShift.expectedH2Version", newestH2)
    systemProperty("exposedShift.expectedSqliteJdbcVersion", newestSqliteJdbc)
}

tasks.named<Test>("integrationTest") {
    systemProperty("exposedShift.expectedExposedVersion", catalogVersion("exposed-lowest"))
    systemProperty("exposedShift.expectedH2Version", newestH2)
    systemProperty("exposedShift.expectedSqliteJdbcVersion", newestSqliteJdbc)
}

fun registerExposedLanes(
    entry: String,
    exposedVersion: String,
    h2Version: String = newestH2,
    sqliteJdbcVersion: String = newestSqliteJdbc,
    withIntegration: Boolean = true,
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
                if (requested.group == "com.h2database" && requested.name == "h2") {
                    useVersion(h2Version)
                }
                if (requested.group == "org.xerial" && requested.name == "sqlite-jdbc") {
                    useVersion(sqliteJdbcVersion)
                }
            }
        }

    tasks.register<Test>("test$capitalized") {
        group = "verification"
        description = "Runs the unit tests against Exposed $exposedVersion."
        testClassesDirs = testOutput.classesDirs
        classpath = testOutput + mainOutput + matrixClasspath
        systemProperty("exposedShift.expectedExposedVersion", exposedVersion)
        systemProperty("exposedShift.expectedH2Version", h2Version)
        systemProperty("exposedShift.expectedSqliteJdbcVersion", sqliteJdbcVersion)
        useJUnitPlatform {
            excludeTags("integration", "benchmark")
        }
    }

    if (!withIntegration) return

    tasks.register<Test>("integrationTest$capitalized") {
        group = "verification"
        description = "Runs the tests tagged integration against Exposed $exposedVersion."
        testClassesDirs = testOutput.classesDirs
        classpath = testOutput + mainOutput + matrixClasspath
        systemProperty("exposedShift.expectedExposedVersion", exposedVersion)
        systemProperty("exposedShift.expectedH2Version", h2Version)
        systemProperty("exposedShift.expectedSqliteJdbcVersion", sqliteJdbcVersion)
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

// Unit tests against the oldest declared embedded drivers (H2, sqlite-jdbc) and the lowest Exposed.
registerExposedLanes(
    "embeddedLowest",
    catalogVersion("exposed-lowest"),
    h2Version = catalogVersion("db-h2-oldest"),
    sqliteJdbcVersion = catalogVersion("db-sqlite-jdbc-oldest"),
    withIntegration = false,
)

providers.gradleProperty("exposedCandidate").orNull?.let { candidate ->
    require(Regex("""1\.\d+\.\d+""").matches(candidate)) {
        "exposedCandidate must be an Exposed 1.x release such as 1.7.0, got '$candidate'"
    }
    registerExposedLanes("candidate", candidate)
}
