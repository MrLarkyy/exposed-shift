package io.github.mrlarkyy.exposedshift.testing

import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import kotlin.test.Test

class SchemaDriftReadmeTest {
    @Suppress("ktlint:standard:property-naming")
    private val Users = DriftUsers

    @Suppress("ktlint:standard:property-naming")
    private val Items = DriftItems

    @Test
    fun `the drift example is the one shown and it runs`() {
        val database = DriftSupport.newH2()

        // readme:drift
        val registry = MigrationRegistry.build { sql("db/migration") }
        SchemaDrift.check(database, registry, listOf(Users, Items)).assertNoDrift()
        // readme:end
    }
}
