package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table with two columns whose names are quoted, one of them with a space. */
object DriftQuoted : Table("quoted_items") {
    val id = integer("id")
    val title = varchar("\"Title\"", 50)
    val spaced = varchar("\"My Title\"", 50)

    override val primaryKey = PrimaryKey(id)
}
