package io.github.mrlarkyy.exposedshift.testing

import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.util.UUID
import kotlin.test.assertTrue

object DriftSupport {
    val tables = listOf(DriftUsers, DriftItems)

    fun newH2(): Database = Database.connect("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")

    fun registry(location: String): MigrationRegistry = MigrationRegistry.build { sql(location) }

    /**
     * Creates [DriftQuoted] in [database] and checks that its quoted columns are compared and ignored by their
     * names without quotes: none is reported missing or unexpected, and no ignore entry is refused as stale.
     */
    fun assertQuotedColumnsMatch(database: Database) {
        transaction(database) { SchemaUtils.create(DriftQuoted) }
        val plain = SchemaDrift.compare(database, listOf(DriftQuoted))
        assertTrue(plain.missingColumns.isEmpty() && plain.unexpectedColumns.isEmpty(), plain.toString())
        val ignored =
            SchemaDrift.compare(database, listOf(DriftQuoted)) {
                ignoreColumnTypes("quoted_items.title")
                ignoreColumns("quoted_items.my title")
                ignoreColumnTypes("quoted_items.my title")
            }
        assertTrue(ignored.missingColumns.isEmpty() && ignored.unexpectedColumns.isEmpty(), ignored.toString())
    }
}
