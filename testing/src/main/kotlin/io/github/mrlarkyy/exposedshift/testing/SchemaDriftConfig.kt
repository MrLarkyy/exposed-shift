package io.github.mrlarkyy.exposedshift.testing

/** The validated form of [SchemaDriftOptions]; names are lower case for case-insensitive matching. */
internal data class SchemaDriftConfig(
    val historyTable: String,
    val ignoredTables: Set<String>,
    val ignoredColumns: Set<Pair<String, String>>,
)
