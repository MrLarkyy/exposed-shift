package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table declared with backticks in its name, which MySQL and MariaDB accept as quoting. */
object DriftBacktick : Table("`ticks`") {
    val id = integer("id")
    val note = varchar("note", 50)
}
