package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table whose primary key is an integer that is not auto incremented. */
object DriftKeyed : Table("drift_keyed") {
    val id = integer("id")
    val code = varchar("code", 20)

    override val primaryKey = PrimaryKey(id)
}
