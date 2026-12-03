package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName

/** The validated settings of a [Shift]. */
internal data class ShiftConfig(
    val historyTable: HistoryTableName,
    val appliedBy: String,
    val baseline: Migration?,
)
