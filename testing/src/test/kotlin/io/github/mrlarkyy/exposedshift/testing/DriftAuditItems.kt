package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table declared in the schema `audit`, to meet a database that has `items` only in its default schema. */
object DriftAuditItems : Table("audit.items") {
    val id = integer("id")

    override val primaryKey = PrimaryKey(id)
}
