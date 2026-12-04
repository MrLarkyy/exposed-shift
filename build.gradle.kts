plugins {
    base
    id("shift.ktlint")
}

val versions = libs.versions

val readme = providers.fileContents(layout.projectDirectory.file("README.md")).asText
val exposedRoles =
    mapOf(
        "lowest" to versions.exposed.lowest.get(),
        "current" to versions.exposed.current.get(),
        "newest" to versions.exposed.newest.get(),
    )
val kotlinApiVersion = versions.kotlin.api.get()
val jdkVersion = versions.jdk.get()

val checkReadmeVersions =
    tasks.register("checkReadmeVersions") {
        group = "verification"
        description = "Fails when the README's supported versions table differs from gradle/libs.versions.toml."
        val readmeText = readme
        val roles = exposedRoles
        val kotlinApi = kotlinApiVersion
        val jdk = jdkVersion
        doLast {
            val text = readmeText.orNull ?: error("README.md is missing")
            val section =
                text
                    .lineSequence()
                    .dropWhile { it.trim() != "## Supported versions" }
                    .drop(1)
                    .takeWhile { !it.startsWith("## ") }
                    .toList()
            check(section.isNotEmpty()) { "README.md has no '## Supported versions' section" }
            val rows =
                section
                    .map { it.trim() }
                    .filter { it.startsWith("|") }
                    .map { row -> row.trim('|').split('|').map { it.trim() } }
                    .filter { it.size >= 2 && !it[0].all { c -> c == '-' || c == ':' } }

            val problems = mutableListOf<String>()
            val versionToRoles = roles.entries.groupBy({ it.value }, { it.key })
            val exposedRows = rows.filter { it[0].matches(Regex("""\d+\.\d+[0-9A-Za-z.+-]*""")) }
            for ((version, expectedRoles) in versionToRoles) {
                val matching = exposedRows.filter { it[0] == version }
                if (matching.size != 1) {
                    problems += "Exposed $version must have exactly one row, found ${matching.size}"
                    continue
                }
                val status = matching.single()[1].lowercase()
                val statusWords = Regex("[a-z]+").findAll(status).map { it.value }.toSet()
                for (role in roles.keys) {
                    val shouldHave = role in expectedRoles
                    if (shouldHave != (role in statusWords)) {
                        problems += "Exposed $version row must ${if (shouldHave) "" else "not "}say '$role'"
                    }
                }
            }
            exposedRows.filter { it[0] !in versionToRoles }.forEach { problems += "Stale Exposed row ${it[0]}" }

            fun platformRow(name: String): List<String>? {
                val matching = rows.filter { it[0] == name }
                if (matching.size != 1) problems += "Platform table must have exactly one '$name' row, found ${matching.size}"
                return matching.singleOrNull()
            }
            platformRow("Kotlin")?.let {
                if (!it[1].matches(Regex("""${Regex.escape(kotlinApi)}(\s.*)?"""))) {
                    problems += "Kotlin row '${it[1]}' does not start with $kotlinApi (kotlin-api)"
                }
            }
            platformRow("JVM")?.let {
                if (!it[1].matches(Regex("""${Regex.escape(jdk)}(\s.*)?"""))) {
                    problems += "JVM row '${it[1]}' does not start with $jdk (jdk)"
                }
            }
            check(problems.isEmpty()) {
                "README.md '## Supported versions' disagrees with gradle/libs.versions.toml: ${problems.joinToString("; ")}"
            }
        }
    }

// README row name -> catalog key prefix; the catalog holds `db-<key>-oldest` and `db-<key>-newest`.
val readmeDatabases =
    mapOf(
        "PostgreSQL" to "postgresql",
        "MySQL" to "mysql",
        "MariaDB" to "mariadb",
        "H2" to "h2",
        "SQLite" to "sqlite-jdbc",
    ).mapValues { (_, key) ->
        val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")
        listOf("oldest", "newest").map { end -> catalog.findVersion("db-$key-$end").get().requiredVersion }
    }

val checkReadmeDatabases =
    tasks.register("checkReadmeDatabases") {
        group = "verification"
        description = "Fails when the README's tested database versions differ from the db-* versions in gradle/libs.versions.toml."
        val readmeText = readme
        val databases = readmeDatabases
        doLast {
            val text = readmeText.orNull ?: error("README.md is missing")
            val section =
                text
                    .lineSequence()
                    .dropWhile { it.trim() != "## Supported versions" }
                    .drop(1)
                    .takeWhile { !it.startsWith("## ") }
                    .toList()
            check(section.isNotEmpty()) { "README.md has no '## Supported versions' section" }
            val rows =
                section
                    .map { it.trim() }
                    .filter { it.startsWith("|") }
                    .map { row -> row.trim('|').split('|').map { it.trim() } }

            val problems = mutableListOf<String>()
            val databaseRows =
                section
                    .map { it.trim() }
                    .dropWhile { !(it.startsWith("|") && it.trim('|').split('|')[0].trim() == "Database") }
                    .drop(2)
                    .takeWhile { it.startsWith("|") }
                    .map { row -> row.trim('|').split('|').map { it.trim() } }
            databaseRows.filter { it[0] !in databases }.forEach {
                problems += "Database table has a row '${it[0]}' that is not in readmeDatabases; add it to the map in build.gradle.kts"
            }
            for ((name, expected) in databases) {
                val matching = rows.filter { it[0] == name }
                if (matching.size != 1) {
                    problems += "Database table must have exactly one '$name' row, found ${matching.size}"
                    continue
                }
                val cells = matching.single().drop(1)
                if (cells != expected) {
                    problems += "$name row says ${cells.joinToString(" to ")} but the catalog says ${expected.joinToString(" to ")}"
                }
            }
            check(problems.isEmpty()) {
                "README.md '## Supported versions' disagrees with gradle/libs.versions.toml: ${problems.joinToString("; ")}"
            }
        }
    }

tasks.check {
    dependsOn(checkReadmeVersions, checkReadmeDatabases, gradle.includedBuild("build-logic").task(":test"))
}

val buildLogicKtlint = gradle.includedBuild("build-logic").task(":ktlintCheck")

tasks.named("ktlintCheck") {
    dependsOn(buildLogicKtlint)
}
