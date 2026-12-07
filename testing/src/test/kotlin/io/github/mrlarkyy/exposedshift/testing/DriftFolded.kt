package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table with a lower-case column name, which Exposed writes unquoted, so PostgreSQL and H2 fold its case. */
object DriftFolded : Table("folded_items") {
    val id = integer("id")
    val firstname = varchar("firstname", 50)

    override val primaryKey = PrimaryKey(id)
}
