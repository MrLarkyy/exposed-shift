package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

/** A table in the schema `ledger`, which is not the current schema of the test databases. */
object DriftLedgerItems : Table("ledger.entries") {
    val id = integer("id")
    val note = varchar("note", 50)
}
