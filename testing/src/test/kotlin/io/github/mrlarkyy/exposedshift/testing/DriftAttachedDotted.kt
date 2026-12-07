package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table of the SQLite schema `attached` whose quoted name holds a dot. */
object DriftAttachedDotted : Table("attached.\"my.table\"") {
    val id = integer("id")
    val note = varchar("note", 50)

    override val primaryKey = PrimaryKey(id)
}
