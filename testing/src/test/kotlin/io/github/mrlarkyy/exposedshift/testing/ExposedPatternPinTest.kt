package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.migration.jdbc.MigrationUtils
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Pins how the Exposed on the test classpath reads the columns of a table whose name contains an underscore. The
 * drift check removes the statements this behaviour produces; when Exposed escapes the pattern, this test fails and the
 * workaround in the live schema read can go.
 */
class ExposedPatternPinTest {
    @Test
    fun `exposed reads the columns of a look-alike table as columns of an underscore table`() {
        val database = DriftSupport.newH2()
        val statements =
            transaction(database) {
                exec("CREATE TABLE a_b (id INT NOT NULL, note VARCHAR(50) NOT NULL)")
                exec("CREATE TABLE aXb (id INT NOT NULL, extra VARCHAR(50) NOT NULL)")
                MigrationUtils.statementsRequiredForDatabaseMigration(DriftUnderscore, withLogs = false)
            }
        assertTrue(
            statements.any { it.contains("DROP COLUMN", ignoreCase = true) && it.contains("extra", ignoreCase = true) },
            "Exposed ${System.getProperty("exposedShift.expectedExposedVersion")} changed the metadata read; " +
                "revisit LiveSchema.columns/dropsAbsentColumn and the README note. Statements: $statements",
        )
    }
}
