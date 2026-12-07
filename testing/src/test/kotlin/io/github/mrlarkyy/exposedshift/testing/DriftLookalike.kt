package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table that the pattern `a_b` also matches. */
object DriftLookalike : Table("aXb") {
    val id = integer("id")
    val extra = varchar("extra", 50)
}
