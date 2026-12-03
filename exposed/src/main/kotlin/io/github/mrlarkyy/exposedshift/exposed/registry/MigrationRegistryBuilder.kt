package io.github.mrlarkyy.exposedshift.exposed.registry

import io.github.mrlarkyy.exposedshift.core.loader.SqlResourceLimits
import io.github.mrlarkyy.exposedshift.core.loader.SqlResourceLoader
import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.core.migration.MigrationKind
import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction

/**
 * Collects the migrations of a [MigrationRegistry]: SQL files from a classpath location and Kotlin migrations.
 * There is no classpath scanning, only the locations named here are read.
 *
 * Every version may be used once across all sources, `1` and `1.0` being the same version. A duplicate fails with
 * an error naming both origins, a resource path or `Kotlin migration "<description>"`.
 *
 * The builder is only valid inside [MigrationRegistry.build]; any call after that block ended, for example from a
 * migration body, throws [IllegalStateException]. It is not thread-safe.
 */
public class MigrationRegistryBuilder internal constructor() {
    private val origins = HashMap<MigrationVersion, String>()
    private val registered = ArrayList<RegisteredMigration>()
    private val locations = HashSet<String>()
    private var closed = false

    /**
     * Adds the SQL migrations of the classpath directory [location], for example `db/migration`, named
     * `V<version>__<description>.sql`. The files are read at once, see
     * [io.github.mrlarkyy.exposedshift.core.loader.SqlResourceLoader] for the rules, and all of them must have
     * versions not yet registered. A location, with or without a trailing `/`, can be added once.
     *
     * A call that fails changes nothing: no migration of the location is registered, so the build block may catch
     * the error and go on.
     *
     * @param limits the bounds on names, sizes and counts of the files.
     * @param classLoader the class loader that resolves the location; by default the thread context class loader,
     *   or the loader of this library if there is none.
     * @throws IllegalArgumentException if the location or a file is invalid, or a version is registered twice.
     * @throws IllegalStateException if the registry is already built, or the location was added before.
     * @throws java.io.UncheckedIOException if reading the classpath fails.
     */
    public fun sql(
        location: String,
        limits: SqlResourceLimits = SqlResourceLimits.DEFAULT,
        classLoader: ClassLoader? = null,
    ) {
        checkOpen()
        val normalized = location.removeSuffix("/")
        check(normalized !in locations) { "The SQL location ${normalized.quotedForMessage()} is already registered" }
        val loader = if (classLoader == null) SqlResourceLoader(limits = limits) else SqlResourceLoader(classLoader, limits)
        val loaded = loader.load(location)
        for (migration in loaded) {
            requireFree(migration.migration.version, migration.resource.quotedForMessage())
        }
        locations.add(normalized)
        for (migration in loaded) {
            origins[migration.migration.version] = migration.resource.quotedForMessage()
            registered.add(RegisteredMigration.Sql(migration))
        }
    }

    /**
     * Adds a migration written in Kotlin. The [body] runs inside a transaction, where it can use `SchemaUtils` or
     * raw SQL, when the runner applies the migration.
     *
     * The checksum is `MigrationChecksum.ofText("kotlin\n<version>\n<description>")` with the version as written
     * here. It covers only the identity: a change to [body] is not detected, so change the description or add a new
     * version instead of editing an applied migration.
     *
     * ```
     * kotlin("2", "create users") { SchemaUtils.create(Users) }
     * ```
     *
     * @throws IllegalArgumentException if [version] or [description] is invalid, or the version is registered twice.
     * @throws IllegalStateException if the registry is already built.
     */
    public fun kotlin(
        version: String,
        description: String,
        body: JdbcTransaction.() -> Unit,
    ) {
        checkOpen()
        val parsed = MigrationVersion.parse(version)
        val migration = Migration(parsed, description, MigrationKind.KOTLIN, KotlinMigrationChecksum.of(version, description))
        val origin = "Kotlin migration ${description.quotedForMessage()}"
        requireFree(parsed, origin)
        origins[parsed] = origin
        registered.add(RegisteredMigration.Kotlin(migration, body))
    }

    internal fun seal(): List<RegisteredMigration> {
        checkOpen()
        closed = true
        return registered
    }

    private fun checkOpen() {
        check(!closed) { "The registry is already built, its builder cannot be used any more" }
    }

    private fun requireFree(
        version: MigrationVersion,
        origin: String,
    ) {
        val other = origins[version]
        require(other == null) { "Duplicate migration version \"$version\": $other and $origin" }
    }
}
