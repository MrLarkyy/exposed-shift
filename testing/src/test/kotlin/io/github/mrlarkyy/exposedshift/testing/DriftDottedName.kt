package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table whose quoted name has a dot: the dot is part of the name, not a schema separator. */
object DriftDottedName : Table("\"my.table\"") {
    val id = integer("id")
    val note = varchar("note", 50)

    override val primaryKey = PrimaryKey(id)
}
