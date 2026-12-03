package io.github.mrlarkyy.exposedshift.core.loader

import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.core.migration.quotedForMessage

/**
 * A migration read from a SQL file on the classpath, together with its SQL text.
 *
 * [sql] is the file content as UTF-8 text, only a leading byte order mark removed; line endings and everything
 * else are kept verbatim, while [Migration.checksum] normalises them. The loader never builds or changes SQL.
 *
 * Instances are immutable and thread-safe. [toString] leaves the SQL text out.
 *
 * @property migration the migration metadata: version and description from the file name, kind
 *   [io.github.mrlarkyy.exposedshift.core.migration.MigrationKind.SQL], and the checksum of [sql].
 * @property sql the SQL text of the file.
 * @property resource the classpath resource path the migration was read from, such as `db/migration/V1__init.sql`.
 */
public class SqlMigration internal constructor(
    public val migration: Migration,
    public val sql: String,
    public val resource: String,
) {
    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is SqlMigration && migration == other.migration && sql == other.sql && resource == other.resource)

    override fun hashCode(): Int {
        var result = migration.hashCode()
        result = 31 * result + sql.hashCode()
        result = 31 * result + resource.hashCode()
        return result
    }

    override fun toString(): String = "SqlMigration(migration=$migration, resource=${resource.quotedForMessage(MAX_RENDERED_NAME_CHARS)})"
}
