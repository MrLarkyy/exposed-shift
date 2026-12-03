package io.github.mrlarkyy.exposedshift.core.loader

import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import io.github.mrlarkyy.exposedshift.core.migration.MigrationKind
import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion
import io.github.mrlarkyy.exposedshift.core.migration.quotedForMessage

private const val EXTENSION = ".sql"
private const val SEPARATOR = "__"
private val VALIDATION_CHECKSUM = MigrationChecksum.ofText("validation")

/** The parsed form of a file name `V<version>__<description>.sql`. */
internal class SqlFileName private constructor(
    val resource: String,
    val version: MigrationVersion,
    val description: String,
) {
    fun toMigration(checksum: MigrationChecksum): Migration = Migration(version, description, MigrationKind.SQL, checksum)

    companion object {
        /** Returns null for a file that is not a SQL file at all: other extensions are ignored. */
        fun parse(
            location: ClasspathLocation,
            name: String,
            limits: SqlResourceLimits,
        ): SqlFileName? {
            if (!name.endsWith(EXTENSION, ignoreCase = true)) return null
            val resource = location.resourcePath(name)
            if (name.length > limits.maxFileNameLength) {
                fail(resource, "the file name has ${name.length} characters, at most ${limits.maxFileNameLength}")
            }
            if (!name.endsWith(EXTENSION)) fail(resource, "the extension must be exactly \"$EXTENSION\" in lowercase")
            if (name[0] != 'V') fail(resource, "the name must start with an uppercase V: V<version>__<description>.sql")
            val separator = name.indexOf(SEPARATOR)
            if (separator < 2) fail(resource, "the name must have the form V<version>__<description>.sql")
            val descriptionStart = separator + SEPARATOR.length
            val descriptionEnd = name.length - EXTENSION.length
            if (descriptionStart >= descriptionEnd) fail(resource, "the description is empty")
            val version =
                try {
                    MigrationVersion.parse(name.substring(1, separator))
                } catch (e: IllegalArgumentException) {
                    throw IllegalArgumentException("Invalid SQL migration file ${render(resource)}: ${e.message}", e)
                }
            val description = name.substring(descriptionStart, descriptionEnd).replace('_', ' ')
            try {
                Migration(version, description, MigrationKind.SQL, VALIDATION_CHECKSUM)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("Invalid SQL migration file ${render(resource)}: ${e.message}", e)
            }
            return SqlFileName(resource, version, description)
        }

        private fun render(resource: String): String = resource.quotedForMessage(MAX_RENDERED_NAME_CHARS)

        private fun fail(
            resource: String,
            reason: String,
        ): Nothing = throw IllegalArgumentException("Invalid SQL migration file ${render(resource)}: $reason")
    }
}
