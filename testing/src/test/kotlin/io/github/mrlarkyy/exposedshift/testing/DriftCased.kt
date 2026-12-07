package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table with a mixed-case column name, which PostgreSQL and H2 need quoted in every statement. */
object DriftCased : Table("cased_items") {
    val id = integer("id")
    val firstName = varchar("firstName", 50)

    override val primaryKey = PrimaryKey(id)
}
