import io.github.mrlarkyy.exposedshift.build.ReleaseGuard
import io.github.mrlarkyy.exposedshift.build.VerifyPublicationTask
import org.gradle.api.provider.Provider
import org.gradle.api.publish.maven.tasks.GenerateMavenPom
import org.gradle.api.publish.maven.tasks.PublishToMavenRepository
import org.gradle.api.publish.tasks.GenerateModuleMetadata
import org.gradle.jvm.tasks.Jar

plugins {
    java
    `maven-publish`
    signing
}

java {
    withSourcesJar()
    withJavadocJar()
}

val licenseFile = rootProject.layout.projectDirectory.file("LICENSE")
val readmeFile = rootProject.layout.projectDirectory.file("README.md")

// The javadoc task has no Java sources to document, so the jar carries the README to stay a valid, non-empty artifact.
tasks.named<Jar>("javadocJar") {
    from(readmeFile)
}

listOf("jar", "sourcesJar", "javadocJar").forEach { name ->
    tasks.named<Jar>(name) {
        from(licenseFile) {
            into("META-INF")
        }
    }
}

val repositoryUrl = "https://github.com/MrLarkyy/exposed-shift"
val artifactName = "exposed-shift-${project.name}"

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
            artifactId = artifactName
            pom {
                name = artifactName
                description = provider { project.description }
                url = repositoryUrl
                licenses {
                    license {
                        name = "Apache License, Version 2.0"
                        url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
                        distribution = "repo"
                    }
                }
                developers {
                    developer {
                        id = "MrLarkyy"
                        name = "MrLarkyy"
                        url = "https://github.com/MrLarkyy"
                    }
                }
                scm {
                    url = repositoryUrl
                    connection = "scm:git:https://github.com/MrLarkyy/exposed-shift.git"
                    developerConnection = "scm:git:ssh://git@github.com/MrLarkyy/exposed-shift.git"
                }
                issueManagement {
                    system = "GitHub Issues"
                    url = "$repositoryUrl/issues"
                }
            }
        }
    }
    repositories {
        maven {
            name = "staging"
            url = uri(rootProject.layout.buildDirectory.dir("staging-deploy"))
        }
    }
}

fun signingVariable(name: String): Provider<String> = providers.environmentVariable(name).filter { ReleaseGuard.signingValue(it) != null }

val signingKey = signingVariable("SIGNING_KEY")
val signingPassword = signingVariable("SIGNING_PASSWORD")
val signingKeyId = signingVariable("SIGNING_KEY_ID")
val signed = signingKey.isPresent

if (signed) {
    signing {
        if (signingKeyId.isPresent) {
            useInMemoryPgpKeys(signingKeyId.get(), signingKey.get(), signingPassword.orNull)
        } else {
            useInMemoryPgpKeys(signingKey.get(), signingPassword.orNull)
        }
        sign(publishing.publications["maven"])
    }
}

val publishedVersion = project.version.toString()

tasks.withType<PublishToMavenRepository>().configureEach {
    val isSigned = signed
    val versionText = publishedVersion
    doFirst {
        ReleaseGuard.problem(versionText, isSigned)?.let { throw IllegalStateException(it) }
    }
}

val verifyPublication =
    tasks.register<VerifyPublicationTask>("verifyPublication") {
        group = "verification"
        description = "Checks the generated POM, module metadata and jars of the Maven publication."
        pomFile = layout.file(tasks.named<GenerateMavenPom>("generatePomFileForMavenPublication").map { it.destination })
        moduleFile = tasks.named<GenerateModuleMetadata>("generateMetadataFileForMavenPublication").flatMap { it.outputFile }
        mainJar = tasks.named<Jar>("jar").flatMap { it.archiveFile }
        sourcesJar = tasks.named<Jar>("sourcesJar").flatMap { it.archiveFile }
        javadocJar = tasks.named<Jar>("javadocJar").flatMap { it.archiveFile }
        groupId = project.group.toString()
        artifactId = artifactName
        publishedVersion = project.version.toString()
        moduleName = project.name
    }

tasks.named("check") {
    dependsOn(verifyPublication)
}
