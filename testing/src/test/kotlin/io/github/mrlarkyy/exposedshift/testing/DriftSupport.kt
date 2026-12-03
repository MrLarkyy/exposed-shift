package io.github.mrlarkyy.exposedshift.testing

import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import org.jetbrains.exposed.v1.jdbc.Database
import java.util.UUID

object DriftSupport {
    val tables = listOf(DriftUsers, DriftItems)

    fun newH2(): Database = Database.connect("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")

    fun registry(location: String): MigrationRegistry = MigrationRegistry.build { sql(location) }
}
