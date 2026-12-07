package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table of the SQLite schema `attached` with an index that the database lacks. */
object DriftAttachedIndexed : Table("attached.indexed") {
    val id = integer("id")
    val title = varchar("title", 50).index()

    override val primaryKey = PrimaryKey(id)
}
