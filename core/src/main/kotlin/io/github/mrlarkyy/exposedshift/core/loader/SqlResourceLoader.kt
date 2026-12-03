package io.github.mrlarkyy.exposedshift.core.loader

import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion
import io.github.mrlarkyy.exposedshift.core.migration.quotedForMessage

/**
 * Loads versioned SQL migrations from one named classpath location, for example `db/migration`.
 *
 * - Only `ClassLoader.getResources(location)` is asked: the classpath is never scanned. Only `file:` and `jar:`
 *   URLs are supported (tested; nested jars of application servers and Spring Boot are not), others fail naming
 *   the protocol. A jar must contain an entry for the directory itself, as `jar` and Gradle do by default.
 * - Files directly in the location are read; subdirectories are ignored, as are files whose extension is not
 *   `.sql`. Every file ending in `.sql` in any letter case must be named `V<version>__<description>.sql` with
 *   an uppercase `V`, a [MigrationVersion] such as `2024.10.01`, two underscores, and a description in which
 *   each `_` stands for a space, for example `V2__add_users.sql`.
 * - Files are read as strict UTF-8 within the [SqlResourceLimits]; a leading byte order mark is removed and the
 *   checksum is [MigrationChecksum.ofText] of the text.
 * - The result is sorted by version. A location without any migration, a resource path found in two classpath
 *   roots, and two files with equal versions (`V1` and `V1.0`) are errors.
 *
 * Every error is an [IllegalArgumentException] naming the file or the location, or an
 * [java.io.UncheckedIOException] if the classpath cannot be read. The loader keeps no state and caches nothing, so
 * instances are thread-safe, and each call reads the classpath anew.
 *
 * ```
 * val migrations = SqlResourceLoader().load("db/migration")
 * ```
 *
 * @param classLoader the class loader that resolves the location; by default the thread context class loader,
 *   or the loader of this library if there is none.
 * @param limits the bounds on file names, sizes and counts.
 */
public class SqlResourceLoader(
    private val classLoader: ClassLoader = defaultClassLoader(),
    private val limits: SqlResourceLimits = SqlResourceLimits.DEFAULT,
) {
    /**
     * Loads all migrations of [location], a classpath directory such as `db/migration` (one trailing `/` is
     * accepted). The location has 1 to 255 characters in segments of `A-Z a-z 0-9 . _ -` separated by `/`; empty,
     * `.` and `..` segments, a leading `/`, a `\` and a `classpath:` prefix are rejected.
     *
     * @return the migrations in ascending version order.
     * @throws IllegalArgumentException if the location, a file name or a file is invalid or exceeds a limit, or
     *   the location holds no migration.
     * @throws java.io.UncheckedIOException if reading the classpath fails.
     */
    public fun load(location: String): List<SqlMigration> {
        val parsed = ClasspathLocation.parse(location)
        val reader = BoundedTextReader(limits)
        val resourceRoots = HashMap<String, String>()
        val versionResources = HashMap<MigrationVersion, String>()
        val loaded = ArrayList<SqlMigration>()
        var fileCount = 0
        val roots =
            ClasspathEnumerator(classLoader).forEachRoot(parsed) { root ->
                val names = ArrayList<Pair<ResourceEntry, SqlFileName>>()
                for (entry in root.entries) {
                    val name = SqlFileName.parse(parsed, entry.name, limits) ?: continue
                    names.add(entry to name)
                }
                fileCount += names.size
                if (fileCount > limits.maxFiles) {
                    throw IllegalArgumentException(
                        "Classpath location ${render(parsed.value)} has more than ${limits.maxFiles} SQL files",
                    )
                }
                for ((entry, name) in names) {
                    val otherRoot = resourceRoots.put(name.resource, root.id)
                    if (otherRoot != null) {
                        throw IllegalArgumentException(
                            "Duplicate SQL migration file ${render(name.resource)}: found in ${render(otherRoot)} " +
                                "and ${render(root.id)}",
                        )
                    }
                    val otherResource = versionResources.put(name.version, name.resource)
                    if (otherResource != null) {
                        throw IllegalArgumentException(
                            "Duplicate migration version ${name.version.toString().quotedForMessage()}: " +
                                "${render(otherResource)} and ${render(name.resource)}",
                        )
                    }
                    val sql = reader.read(name.resource) { entry.open() }
                    loaded.add(SqlMigration(name.toMigration(MigrationChecksum.ofText(sql)), sql, name.resource))
                }
            }
        if (roots == 0) {
            throw IllegalArgumentException(
                "Classpath location ${render(parsed.value)} was not found; a jar needs an entry for the directory itself",
            )
        }
        if (loaded.isEmpty()) {
            throw IllegalArgumentException(
                "Classpath location ${render(parsed.value)} has no SQL migrations named V<version>__<description>.sql",
            )
        }
        loaded.sortBy { it.migration.version }
        return loaded
    }

    private fun render(text: String): String = text.quotedForMessage(MAX_RENDERED_NAME_CHARS)
}

private fun defaultClassLoader(): ClassLoader =
    Thread.currentThread().contextClassLoader ?: SqlResourceLoader::class.java.classLoader
