package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

object DriftItems : Table("items") {
    val id = long("id").autoIncrement()
    val userId = integer("user_id").references(DriftUsers.id)
    val title = varchar("title", 50)
    val body = text("body").nullable()
    val active = bool("active").default(true)
    val price = decimal("price", 10, 2)
    val qty = integer("qty").default(0)

    override val primaryKey = PrimaryKey(id)
}
