package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table
import kotlin.uuid.ExperimentalUuidApi

/** A table with one column of each common Exposed type, so the type comparison meets every affinity. */
@OptIn(ExperimentalUuidApi::class)
object DriftTypes : Table("drift_types") {
    /** The values of [kind]. */
    enum class Kind { FIRST, SECOND }

    val small = integer("small")
    val big = long("big")
    val tiny = short("tiny")
    val name = varchar("name", 50)
    val body = text("body")
    val flag = bool("flag")
    val amount = decimal("amount", 10, 2)
    val ratio = double("ratio")
    val single = float("single")
    val raw = binary("raw", 16)
    val letter = char("letter", 1)
    val token = uuid("token")
    val kind = enumerationByName<Kind>("kind", 20)
    val maybe = varchar("maybe", 20).nullable()
}
