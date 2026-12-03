package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

object DriftComments : Table("comments") {
    val id = integer("id").autoIncrement()
    val userId = integer("user_id").references(DriftUsers.id)
    val body = varchar("body", 100)

    override val primaryKey = PrimaryKey(id)
}
