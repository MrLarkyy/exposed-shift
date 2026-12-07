package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table whose quoted name has a double quote in it: the doubled quote stands for one quote of the name. */
object DriftQuoteInName : Table("\"a\"\"b\"") {
    val id = integer("id")
    val note = varchar("note", 50)

    override val primaryKey = PrimaryKey(id)
}
