package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table declared with backticks whose name has a dot: the dot is part of the name on MySQL and MariaDB. */
object DriftBacktickDotted : Table("`my.table`") {
    val id = integer("id")
    val note = varchar("note", 50)
}
