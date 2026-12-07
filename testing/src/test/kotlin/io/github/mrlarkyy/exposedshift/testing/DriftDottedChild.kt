package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table with a foreign key to [DriftDottedName], so the key and index names carry a dotted table name. */
object DriftDottedChild : Table("dotted_child") {
    val id = integer("id")
    val parent = reference("parent_id", DriftDottedName.id)

    override val primaryKey = PrimaryKey(id)
}
