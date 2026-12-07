package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table with a column `b` and a quoted column `x.b`, whose name has a dot but no schema. */
object DriftDotted : Table("dotted_items") {
    val id = integer("id")
    val plain = varchar("b", 50)
    val dotted = varchar("\"x.b\"", 50)

    override val primaryKey = PrimaryKey(id)
}
