package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table named with its schema, which SQLite reads through `pragma_table_info(table, schema)`. */
object DriftQualified : Table("main.drift_qualified") {
    val q = integer("q").default(2)
}
