package io.github.mrlarkyy.exposedshift.exposed.history

import org.jetbrains.exposed.v1.core.ResultRow

/** The layout version of the history table and its marker row (installed_rank 0). */
internal object SchemaHistoryLayout {
    const val CURRENT: Int = 1
    const val MARKER_RANK: Int = 0
    const val MARKER_KIND: String = "LAYOUT"
    const val MARKER_DESCRIPTION: String = "exposed-shift history layout"
    const val MARKER_APPLIED_BY: String = "exposed-shift"
    const val MARKER_CHECKSUM: String = "v1:0000000000000000000000000000000000000000000000000000000000000000"

    /**
     * Checks the marker [row] of table [tableName]: the layout number must be numeric and at most [CURRENT].
     *
     * @throws IllegalStateException if the marker is corrupt or from a newer layout.
     */
    fun checkMarker(
        tableName: HistoryTableName,
        table: SchemaHistoryTable,
        row: ResultRow,
    ) {
        val kind = table.valueOf(row, table.kind, MARKER_RANK)
        check(kind == MARKER_KIND) {
            "History table $tableName, installed_rank $MARKER_RANK: the layout marker is corrupt"
        }
        val layout =
            table.valueOf(row, table.version, MARKER_RANK).let { raw ->
                if (raw.length in 1..VERSION_DIGITS && raw.all { it in '0'..'9' }) raw.toInt() else null
            }
        checkNotNull(layout) { "History table $tableName, installed_rank $MARKER_RANK: the layout marker is corrupt" }
        check(layout <= CURRENT) {
            "History table $tableName has layout $layout, this exposed-shift supports up to $CURRENT; " +
                "upgrade exposed-shift"
        }
        check(layout == CURRENT) {
            "History table $tableName, installed_rank $MARKER_RANK: the layout marker is corrupt"
        }
        table.requireReadable(row, MARKER_RANK)
    }

    private const val VERSION_DIGITS = 9
}
