package io.github.mrlarkyy.exposedshift.testing

import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import kotlin.test.Test
import kotlin.test.assertTrue

class SchemaDriftReadmeTest {
    @Suppress("ktlint:standard:property-naming")
    private val Users = DriftUsers

    @Suppress("ktlint:standard:property-naming")
    private val Items = DriftItems

    @Test
    fun `the drift example is the one shown and it runs`() {
        assertTrue(DRIFT_EXAMPLE in ReadmeSupport.readme(), "README.md does not contain the tested drift example")
        val database = DriftSupport.newH2()

        val registry = MigrationRegistry.build { sql("db/migration") }
        SchemaDrift.check(database, registry, listOf(Users, Items)).assertNoDrift()
    }

    private companion object {
        const val DRIFT_EXAMPLE =
            "val registry = MigrationRegistry.build { sql(\"db/migration\") }\n" +
                "SchemaDrift.check(database, registry, listOf(Users, Items)).assertNoDrift()\n"
    }
}
