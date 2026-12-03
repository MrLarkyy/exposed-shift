package io.github.mrlarkyy.exposedshift.exposed.registry

import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum

/**
 * The checksum of a Kotlin migration. The body of a Kotlin migration cannot be read, so the checksum covers its
 * identity: the text `kotlin`, the version as written and the description, each on its own line, hashed with
 * [MigrationChecksum.ofText]. The identity text is stored data and never changes.
 */
internal object KotlinMigrationChecksum {
    fun of(
        version: String,
        description: String,
    ): MigrationChecksum = MigrationChecksum.ofText("kotlin\n$version\n$description")
}
