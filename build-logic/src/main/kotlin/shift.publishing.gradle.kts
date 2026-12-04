import org.gradle.api.publish.maven.tasks.PublishToMavenRepository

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

val signingKey = providers.environmentVariable("SIGNING_KEY")
val signingPassword = providers.environmentVariable("SIGNING_PASSWORD")
val signingKeyId = providers.environmentVariable("SIGNING_KEY_ID")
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

val release = !project.version.toString().endsWith("-SNAPSHOT")
val publishedVersion = project.version.toString()

tasks.withType<PublishToMavenRepository>().configureEach {
    val isSigned = signed
    val isRelease = release
    val versionText = publishedVersion
    doFirst {
        check(!isRelease || isSigned) {
            "release version $versionText needs the SIGNING_KEY environment variable"
        }
    }
}
