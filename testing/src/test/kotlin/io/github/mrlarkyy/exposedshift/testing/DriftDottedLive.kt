package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** [DriftDotted] without its quoted column `x.b`: the database has `b` only. */
object DriftDottedLive : Table("dotted_items") {
    val id = integer("id")
    val plain = varchar("b", 50)

    override val primaryKey = PrimaryKey(id)
}
