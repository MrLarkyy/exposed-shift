package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A schema qualified table with an auto increment key, which SQLite checks for a rowid alias in that schema. */
object DriftQualifiedKeyed : Table("main.drift_qualified_keyed") {
    val id = integer("id").autoIncrement()
    val label = varchar("label", 20)

    override val primaryKey = PrimaryKey(id)
}
