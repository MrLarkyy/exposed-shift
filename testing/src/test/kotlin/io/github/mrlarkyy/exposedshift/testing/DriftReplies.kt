package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

object DriftReplies : Table("replies") {
    val id = integer("id").autoIncrement()
    val userId = integer("user_id").references(DriftUsers.id, fkName = "Fk_Replies_Author")

    override val primaryKey = PrimaryKey(id)
}
