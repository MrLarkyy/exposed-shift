import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.component.AdhocComponentWithVariants

plugins {
    `java-test-fixtures`
    id("shift.kotlin-library")
    id("shift.version-matrix")
    alias(libs.plugins.jmh)
}

dependencies {
    api(project(":core"))
    api(libs.exposed.core)
    api(libs.exposed.jdbc)
    testImplementation(libs.h2)
    testImplementation(libs.sqlite.jdbc)
    jmh(libs.h2)
    jmh(libs.sqlite.jdbc)
}

jmh {
    jmhVersion = libs.versions.jmh.asProvider()
    resultFormat = "JSON"
    resultsFile = layout.buildDirectory.file("reports/jmh/results.json")
    humanOutputFile = layout.buildDirectory.file("reports/jmh/human.txt")
    profilers = listOf("gc")
    providers.gradleProperty("jmhIncludes").orNull?.let { includes = listOf(it) }
    fork = 1
    warmupIterations = 3
    warmup = "1s"
    iterations = 5
    timeOnIteration = "1s"
}

dependencies {
    testFixturesApi(platform(libs.junit.bom))
    testFixturesApi(libs.junit.jupiter.api)
    testFixturesApi(platform(libs.testcontainers.bom))
    testFixturesApi(libs.testcontainers.postgresql)
    testFixturesApi(libs.testcontainers.mysql)
    testFixturesApi(libs.testcontainers.mariadb)
    testFixturesRuntimeOnly(libs.postgresql)
    testFixturesRuntimeOnly(libs.mysql.connector.j)
    testFixturesRuntimeOnly(libs.mariadb.java.client)
    testFixturesRuntimeOnly(libs.sqlite.jdbc)
    testFixturesRuntimeOnly(libs.h2)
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

// The README example test reads README.md, so an edit to it must rerun the tests.
tasks.withType<Test>().configureEach {
    inputs
        .file(rootProject.file("README.md"))
        .withPropertyName("readme")
        .optional()
}

val javaComponent = components["java"] as AdhocComponentWithVariants
javaComponent.withVariantsFromConfiguration(configurations["testFixturesApiElements"]) { skip() }
javaComponent.withVariantsFromConfiguration(configurations["testFixturesRuntimeElements"]) { skip() }
