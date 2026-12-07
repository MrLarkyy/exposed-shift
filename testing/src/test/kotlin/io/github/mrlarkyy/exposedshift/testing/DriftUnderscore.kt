package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table whose name contains an underscore, which a metadata call reads as a pattern for one character. */
object DriftUnderscore : Table("a_b") {
    val id = integer("id")
    val note = varchar("note", 50)
}
