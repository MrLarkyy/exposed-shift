package io.github.mrlarkyy.exposedshift.testing

/**
 * The validated form of [SchemaDriftOptions]; names are lower case for case-insensitive matching. [lockTable] is
 * left out of the live-only tables but is still compared when an Exposed table declares it.
 */
internal data class SchemaDriftConfig(
    val historyTable: String,
    val lockTable: String,
    val ignoredTables: Set<String>,
    val ignoredTableEntries: Set<String>,
    val ignoredColumns: Set<Pair<String, String>>,
    val ignoredColumnTypes: Set<Pair<String, String>>,
)
