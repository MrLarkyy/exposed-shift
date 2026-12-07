package io.github.mrlarkyy.exposedshift.core.loader

import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion
import io.github.mrlarkyy.exposedshift.core.migration.quotedForMessage
import java.util.Collections

/**
 * Loads versioned SQL migrations from one named classpath location, for example `db/migration`.
 *
 * - `ClassLoader.getResources(location)` is asked. Only `file:` and `jar:`
 *   URLs are supported, others fail naming the protocol, as do `jar:` URLs whose jar is not a local `file:` and
 *   jar URLs nested deeper than one level. The Spring Boot executable jar forms (application classes and one dependency
 *   jar in `BOOT-INF/lib`, `jar:file:` and `jar:nested:`) are read from a local outer jar, nothing is extracted; they
 *   need an entry for the directory itself. A jar built without entries for its directories (some plugin build tools
 *   do that) has nothing under the location's name, so when the class loader is a [java.net.URLClassLoader] the local
 *   jars it names itself (not those of its parents) are also searched, by entry-name prefix; other class loaders need
 *   a jar with directory entries.
 * - Files directly in the location are read; subdirectories are ignored, as are files whose extension is not
 *   `.sql`. Every file ending in `.sql` in any letter case must be named `V<version>__<description>.sql` with
 *   an uppercase `V`, a [MigrationVersion] such as `2024.10.01`, two underscores, and a description in which
 *   each `_` stands for a space, for example `V2__add_users.sql`.
 * - Files are read as strict UTF-8 within the [SqlResourceLimits]; a leading byte order mark is removed and the
 *   checksum is [MigrationChecksum.ofText] of the text.
 * - Every file directly in the location counts against [SqlResourceLimits.maxFiles], whatever its name, and the
 *   count is checked while listing, before any file is read.
 * - The result is sorted by version and read-only. A location without any migration, a resource path found in two classpath
 *   roots, and two files with equal versions (`V1` and `V1.0`) are errors.
 *
 * Every error is an [IllegalArgumentException] naming the file or the location (no message holds a URL or a file
 * system path), or an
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
        val resources = HashSet<String>()
        val versionResources = HashMap<MigrationVersion, String>()
        val loaded = ArrayList<SqlMigration>()
        val roots =
            ClasspathEnumerator(classLoader, limits.maxFiles).forEachRoot(parsed) { root ->
                val names = ArrayList<Pair<ResourceEntry, SqlFileName>>()
                for (entry in root.entries) {
                    val name = SqlFileName.parse(parsed, entry.name, limits) ?: continue
                    names.add(entry to name)
                }
                for ((entry, name) in names) {
                    if (!resources.add(name.resource)) {
                        throw IllegalArgumentException(
                            "Duplicate SQL migration file ${render(name.resource)}: found in two class path roots",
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
                "Classpath location ${render(parsed.value)} was not found",
            )
        }
        if (loaded.isEmpty()) {
            throw IllegalArgumentException(
                "Classpath location ${render(parsed.value)} has no SQL migrations named V<version>__<description>.sql",
            )
        }
        loaded.sortBy { it.migration.version }
        return Collections.unmodifiableList(loaded)
    }

    private fun render(text: String): String = text.quotedForMessage(MAX_RENDERED_NAME_CHARS)
}

private fun defaultClassLoader(): ClassLoader = Thread.currentThread().contextClassLoader ?: SqlResourceLoader::class.java.classLoader
