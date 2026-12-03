package io.github.mrlarkyy.exposedshift.exposed.registry

import io.github.mrlarkyy.exposedshift.core.loader.SqlMigration
import io.github.mrlarkyy.exposedshift.core.migration.Migration
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction

/** A migration of a registry together with what is needed to run it. The runner uses these entries. */
internal sealed interface RegisteredMigration {
    val migration: Migration

    /** A migration read from a SQL file. */
    class Sql(
        val source: SqlMigration,
    ) : RegisteredMigration {
        override val migration: Migration get() = source.migration
    }

    /** A migration written as Kotlin code that runs inside a transaction. */
    class Kotlin(
        override val migration: Migration,
        val body: JdbcTransaction.() -> Unit,
    ) : RegisteredMigration
}
