package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table whose column names are quoted with backticks, as MySQL and MariaDB write them. */
object DriftBackticked : Table("backticked_items") {
    val id = integer("id")
    val title = varchar("`Title`", 50).default("a")
    val spaced = varchar("`My Title`", 50)

    override val primaryKey = PrimaryKey(id)
}
