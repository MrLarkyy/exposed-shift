package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table of the SQLite schema `attached`, which a connection attaches next to `main`. */
object DriftAttachedItems : Table("attached.items") {
    val id = integer("id")
    val title = varchar("title", 50)
    val qty = integer("qty").default(0)

    override val primaryKey = PrimaryKey(id)
}
