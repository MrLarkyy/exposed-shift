package io.github.mrlarkyy.exposedshift.exposed.history

import io.github.mrlarkyy.exposedshift.core.history.HistoryEntry
import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import io.github.mrlarkyy.exposedshift.core.migration.MigrationKind
import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion
import org.jetbrains.exposed.v1.jdbc.Database
import java.time.Instant
import java.util.UUID

internal object HistoryTestSupport {
    fun newDatabase(): Database = Database.connect("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")

    fun entry(
        rank: Int,
        version: String = rank.toString(),
        kind: MigrationKind = MigrationKind.SQL,
        success: Boolean = true,
        appliedAt: Instant = Instant.parse("2024-05-01T10:15:30.123456789Z"),
    ): HistoryEntry =
        HistoryEntry(
            installedRank = rank,
            migration = Migration(MigrationVersion.parse(version), "migration $rank", kind, MigrationChecksum.ofText("sql $rank")),
            appliedBy = "tester $rank",
            appliedAt = appliedAt,
            executionTimeMillis = 10L + rank,
            success = success,
        )
}
