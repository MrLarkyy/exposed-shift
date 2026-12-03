package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

object DriftNotes : Table("notes") {
    val id = integer("id").autoIncrement()
    val name = varchar("name", 50)

    override val primaryKey = PrimaryKey(id)
}
