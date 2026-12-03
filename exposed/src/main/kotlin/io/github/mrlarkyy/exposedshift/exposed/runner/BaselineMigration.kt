package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import io.github.mrlarkyy.exposedshift.core.migration.MigrationKind
import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion

/** Builds the migration that stands for the baseline row of the history table. */
internal object BaselineMigration {
    /**
     * The baseline migration of [version]. Its checksum is the one of the text `baseline`, the version as written
     * and the [description], each on its own line. That identity is stored in the history, so it must not change.
     */
    fun of(
        version: MigrationVersion,
        description: String,
    ): Migration =
        Migration(
            version,
            description,
            MigrationKind.BASELINE,
            MigrationChecksum.ofText("baseline\n$version\n$description"),
        )
}
