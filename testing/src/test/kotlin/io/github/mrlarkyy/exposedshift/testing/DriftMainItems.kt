package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table `items` of the main SQLite database, which has the same name as [DriftAttachedItems] but fewer columns. */
object DriftMainItems : Table("items") {
    val id = integer("id")
    val title = varchar("title", 50)

    override val primaryKey = PrimaryKey(id)
}
