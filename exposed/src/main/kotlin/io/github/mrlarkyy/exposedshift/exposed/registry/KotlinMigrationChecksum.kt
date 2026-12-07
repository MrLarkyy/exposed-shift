package io.github.mrlarkyy.exposedshift.exposed.registry

import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum

/**
 * The checksum of a Kotlin migration. The body of a Kotlin migration cannot be read, so the checksum covers its
 * identity: the text `kotlin`, the version as written and the description, each on its own line, hashed with
 * [MigrationChecksum.ofText]. A migration that runs outside a transaction adds a fourth line, `no-transaction`.
 * The identity text is stored data and never changes.
 */
internal object KotlinMigrationChecksum {
    fun of(
        version: String,
        description: String,
        transactional: Boolean = true,
    ): MigrationChecksum {
        val identity = "kotlin\n$version\n$description"
        return MigrationChecksum.ofText(if (transactional) identity else "$identity\nno-transaction")
    }
}
