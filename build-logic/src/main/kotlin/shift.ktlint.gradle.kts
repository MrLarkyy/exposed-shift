import org.gradle.api.artifacts.VersionCatalogsExtension

plugins {
    id("org.jlleitschuh.gradle.ktlint")
}

val ktlintVersion =
    the<VersionCatalogsExtension>()
        .named("libs")
        .findVersion("ktlint")
        .get()
        .requiredVersion

ktlint {
    version = ktlintVersion
}
