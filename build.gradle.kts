plugins {
    base
}

val readme = providers.fileContents(layout.projectDirectory.file("README.md")).asText
val supportedExposedVersions =
    listOf(
        libs.versions.exposed.lowest.get(),
        libs.versions.exposed.current.get(),
        libs.versions.exposed.newest.get(),
    ).distinct()

val checkReadmeVersions =
    tasks.register("checkReadmeVersions") {
        group = "verification"
        description = "Fails when the README does not list every supported Exposed version."
        doLast {
            val text = readme.orNull ?: error("README.md is missing")
            val missing = supportedExposedVersions.filterNot { text.contains(it) }
            check(missing.isEmpty()) {
                "README.md does not mention the supported Exposed version(s) $missing from gradle/libs.versions.toml"
            }
        }
    }

tasks.check {
    dependsOn(checkReadmeVersions)
}
