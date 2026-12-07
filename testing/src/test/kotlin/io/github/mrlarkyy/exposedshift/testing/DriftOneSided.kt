package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table where column `a` has no default and column `b` has one. */
object DriftOneSided : Table("one_sided") {
    val a = integer("a")
    val b = integer("b").default(2)
}
