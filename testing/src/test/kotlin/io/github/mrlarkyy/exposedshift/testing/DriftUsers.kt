package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

object DriftUsers : Table("users") {
    val id = integer("id").autoIncrement()
    val email = varchar("email", 100).uniqueIndex()

    override val primaryKey = PrimaryKey(id)
}
