package io.github.mrlarkyy.exposedshift.build

import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.util.zip.ZipFile

/** Fails the build when a module's generated POM, module metadata or jars would make an unusable Maven Central publication. */
abstract class VerifyPublicationTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val pomFile: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val moduleFile: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val mainJar: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourcesJar: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val javadocJar: RegularFileProperty

    @get:Input
    abstract val groupId: Property<String>

    @get:Input
    abstract val artifactId: Property<String>

    @get:Input
    abstract val publishedVersion: Property<String>

    @get:Input
    abstract val moduleName: Property<String>

    @TaskAction
    fun verify() {
        val expected = ExpectedPublication(groupId.get(), artifactId.get(), publishedVersion.get())
        val problems =
            PublicationCheck
                .problems(pomFile.get().asFile.readText(), moduleFile.get().asFile.readText(), expected)
                .toMutableList()
        mapOf(
            PublicationJar.MAIN to mainJar,
            PublicationJar.SOURCES to sourcesJar,
            PublicationJar.JAVADOC to javadocJar,
        ).forEach { (jar, file) ->
            val entries = ZipFile(file.get().asFile).use { zip -> zip.entries().asSequence().map { it.name }.toList() }
            problems += PublicationCheck.jarProblems(jar, entries, moduleName.get())
        }
        check(problems.isEmpty()) {
            "publication of ${artifactId.get()} is not ready: ${problems.joinToString("; ")}"
        }
    }
}
