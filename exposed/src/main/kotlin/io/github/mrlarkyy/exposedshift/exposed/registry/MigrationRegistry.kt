package io.github.mrlarkyy.exposedshift.exposed.registry

import io.github.mrlarkyy.exposedshift.core.migration.MigrationSet
import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion
import java.util.Collections

/**
 * The explicit, immutable list of all migrations of an application, from SQL files on the classpath and from
 * Kotlin code. Nothing is discovered by scanning or reflection: only what the [build] block registers exists.
 *
 * The registry is built once and then reused. [migrationSet] holds the ordered, checksummed metadata; the code to
 * run each migration stays inside the registry for the runner. Instances are immutable and thread-safe.
 *
 * ```
 * val registry =
 *     MigrationRegistry.build {
 *         sql("db/migration")
 *         kotlin("3", "create items") { SchemaUtils.create(Items) }
 *     }
 * check(registry.migrationSet.migrations.isNotEmpty())
 * ```
 *
 * @property migrationSet the migrations in ascending version order. An empty registry is valid.
 */
public class MigrationRegistry private constructor(
    public val migrationSet: MigrationSet,
    internal val entries: List<RegisteredMigration>,
) {
    private val byVersion: Map<MigrationVersion, RegisteredMigration> =
        Collections.unmodifiableMap(entries.associateBy { it.migration.version })

    internal fun entry(version: MigrationVersion): RegisteredMigration? = byVersion[version]

    public companion object {
        /**
         * Builds a registry from what [block] registers, validating it completely before returning.
         *
         * @throws IllegalArgumentException if a SQL location or file is invalid, or two migrations share a
         *   version, whatever their source.
         * @throws IllegalStateException if a SQL location is added twice, or the builder is used after the block.
         * @throws java.io.UncheckedIOException if reading the classpath fails.
         */
        @JvmStatic
        public fun build(block: MigrationRegistryBuilder.() -> Unit): MigrationRegistry {
            val builder = MigrationRegistryBuilder()
            builder.block()
            val registered = builder.seal()
            val set = MigrationSet.of(registered.map { it.migration })
            val ordered = registered.sortedBy { it.migration.version }
            return MigrationRegistry(set, Collections.unmodifiableList(ordered))
        }
    }
}
