package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Expression
import org.jetbrains.exposed.v1.core.QueryBuilder
import org.jetbrains.exposed.v1.core.Table
import java.math.BigDecimal

/** A table with one column for each kind of default the SQLite comparison has to read. */
object DriftDefaults : Table("drift_defaults") {
    private val currentTimestamp =
        object : Expression<String>() {
            override fun toQueryBuilder(queryBuilder: QueryBuilder) {
                queryBuilder.append("CURRENT_TIMESTAMP")
            }
        }

    val id = integer("id")
    val count = integer("count").default(5)
    val ratio = decimal("ratio", 10, 2).default(BigDecimal("1.50"))
    val label = varchar("label", 20).default("abc")
    val quoted = varchar("quoted", 20).default("it's")
    val enabled = bool("enabled").default(true)
    val disabled = bool("disabled").default(false)
    val delta = long("delta").default(-3L)
    val blank = varchar("blank", 20).default("")
    val maybe = varchar("maybe", 20).nullable()
    val client = varchar("client", 20).clientDefault { "x" }
    val stamp = varchar("stamp", 30).defaultExpression(currentTimestamp)
}
