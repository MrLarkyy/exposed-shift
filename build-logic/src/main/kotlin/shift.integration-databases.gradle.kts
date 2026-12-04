import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent

plugins {
    id("shift.kotlin-library")
}

// The tested database server versions come from the catalog; the tests resolve their images from these properties.
val catalog = the<VersionCatalogsExtension>().named("libs")
val databaseVersions =
    listOf("postgresql", "mysql", "mariadb").flatMap { server ->
        listOf("oldest", "newest").map { end ->
            "exposedShift.image.$server.$end" to catalog.findVersion("db-$server-$end").get().requiredVersion
        }
    }

tasks.withType<Test>().configureEach {
    databaseVersions.forEach { (name, tag) -> systemProperty(name, tag) }
}

// Each integration lane starts up to six containers; the lanes run one after another so they do not compete for Docker.
abstract class DockerDatabases : BuildService<BuildServiceParameters.None>

val dockerDatabases =
    gradle.sharedServices.registerIfAbsent("dockerDatabases", DockerDatabases::class) {
        maxParallelUsages = 1
    }

tasks.withType<Test>().matching { it.name.startsWith("integrationTest") }.configureEach {
    usesService(dockerDatabases)
    // The console log keeps the message and the cause chain of a failed test, which the short format drops.
    testLogging {
        events(TestLogEvent.FAILED)
        exceptionFormat = TestExceptionFormat.FULL
        showCauses = true
    }
}

// failOnNoDiscoveredTests counts classes before JUnit tag filtering, so a lane whose tag matches nothing needs this check.
tasks.withType<Test>().matching { it.name.startsWith("integrationTest") }.configureEach {
    failOnNoDiscoveredTests = true
    val resultsDir = reports.junitXml.outputLocation
    val taskPath = path
    val reporter = Logging.getLogger("integration-guard")
    doLast {
        val testsAttribute = Regex("""<testsuite [^>]*?\btests="(\d+)"""")
        val skippedAttribute = Regex("""<testsuite [^>]*?\bskipped="(\d+)"""")
        val skipMessage = Regex("""<skipped message="([^"]*)"""")
        val directory = resultsDir.get().asFile
        val resultFiles = directory.listFiles { file -> file.extension == "xml" }.orEmpty()
        var executed = 0
        var skipped = 0
        var firstSkipMessage: String? = null
        for (file in resultFiles) {
            val header = file.useLines { lines -> lines.take(5).joinToString("\n") }
            executed += testsAttribute.find(header)?.let { it.groupValues[1].toInt() } ?: 0
            skipped += skippedAttribute.find(header)?.let { it.groupValues[1].toInt() } ?: 0
            if (firstSkipMessage == null) {
                firstSkipMessage = file.useLines { lines -> lines.firstNotNullOfOrNull { skipMessage.find(it)?.groupValues?.get(1) } }
            }
        }
        check(executed > 0) { "Integration lane $taskPath executed no tests; check the integration tag and the test classes." }
        if (skipped > 0) {
            val reason =
                firstSkipMessage
                    ?.substringAfter("Assumption failed: ")
                    ?.removePrefix("org.opentest4j.TestAbortedException: ")
                    ?.takeIf { it.isNotBlank() }
            val detail = if (reason != null) "First reason: $reason" else "See the test report for the reason."
            reporter.warn("Integration lane $taskPath skipped $skipped of $executed tests. $detail")
        }
    }
}
