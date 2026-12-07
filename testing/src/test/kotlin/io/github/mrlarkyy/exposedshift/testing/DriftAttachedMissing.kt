package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table of a schema that no connection attaches. */
object DriftAttachedMissing : Table("nowhere.items") {
    val id = integer("id")

    override val primaryKey = PrimaryKey(id)
}
