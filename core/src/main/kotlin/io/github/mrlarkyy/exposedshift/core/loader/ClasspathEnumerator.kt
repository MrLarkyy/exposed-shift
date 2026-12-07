package io.github.mrlarkyy.exposedshift.core.loader

import io.github.mrlarkyy.exposedshift.core.migration.quotedForMessage
import java.io.IOException
import java.io.UncheckedIOException
import java.net.JarURLConnection
import java.net.URISyntaxException
import java.net.URL
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile

private const val FILE_PROTOCOL = "file"
private const val JAR_PROTOCOL = "jar"
private const val JAR_FILE_SUFFIX = ".jar"

/**
 * Lists the files directly inside one classpath location. `ClassLoader.getResources` for that location is asked
 * first. A jar built without directory entries has nothing under that name, so when the class loader is a
 * [URLClassLoader], the local jars it names itself (not those of its parents) are also searched, by entry-name prefix; a jar that holds
 * no entry under the location is not a root. File names are never turned into paths: a directory is listed
 * and a jar entry is opened through the entry object, so a name cannot lead outside the location.
 *
 * No exception message holds a URL or a file system path: an I/O failure keeps the class and the stack of the
 * original failure but not its message.
 *
 * Besides plain `jar:file:` URLs, three Spring Boot shapes are read with the same limits and nothing is extracted:
 * - the application classes, `jar:file:<jar>!/BOOT-INF/classes!/<location>` and
 *   `jar:nested:<jar>/!BOOT-INF/classes/!/<location>`, straight from the local outer jar;
 * - a dependency jar, `jar:file:<jar>!/BOOT-INF/lib/<dep>.jar!/<location>` and
 *   `jar:nested:<jar>/!BOOT-INF/lib/<dep>.jar!/<location>`, through the `JarURLConnection` the launcher
 *   returns for the URL.
 *
 * The outer jar must be a local file and the jar must have directory entries (without them the launcher returns
 * no URL). A location nested deeper than one jar is refused, and so is a connection that reports another entry
 * than the location, as the JDK's own handler does outside a launcher.
 */
internal class ClasspathEnumerator(
    private val classLoader: ClassLoader,
    private val maxFiles: Int,
) {
    /** The files of one classpath root (a directory or a jar), sorted by name. */
    class Root(
        val entries: List<ResourceEntry>,
    )

    private var listed = 0

    /**
     * Calls [action] for every root that contains [location], in class path order, and returns their number.
     * Every file listed, whatever its name, counts against the maximum of files of the location, and the listing
     * stops with an [IllegalArgumentException] as soon as it is exceeded, before any file is read.
     */
    fun forEachRoot(
        location: ClasspathLocation,
        action: (Root) -> Unit,
    ): Int {
        listed = 0
        val urls =
            try {
                classLoader.getResources(location.value)
            } catch (e: IOException) {
                throw ioFailure("Cannot look up classpath location ${render(location)}", e)
            }
        var roots = 0
        val jarsListed = HashSet<Path>()
        while (urls.hasMoreElements()) {
            val url = urls.nextElement()
            roots++
            try {
                when (url.protocol) {
                    FILE_PROTOCOL -> {
                        directoryRoot(url, location, action)
                    }

                    JAR_PROTOCOL -> {
                        jarRoot(url, location, jarsListed, action)
                    }

                    else -> {
                        throw IllegalArgumentException(
                            "Classpath location ${render(location)} resolves to the unsupported protocol " +
                                "${url.protocol.quotedForMessage()}, only \"file\" and \"jar\" are supported",
                        )
                    }
                }
            } catch (e: IOException) {
                throw ioFailure("Cannot read classpath location ${render(location)}", e)
            }
        }
        return roots + loaderJarRoots(location, jarsListed, action)
    }

    /**
     * The jars the [URLClassLoader] [classLoader] itself names that [ClassLoader.getResources] did not return because
     * they have no entry for the location's directory, searched by entry-name prefix. The parents are not searched:
     * a plugin loader names the jar of the plugin, and the jars of a server or a container are not ours to read. A jar
     * that cannot be read is skipped, as the class loader skips it.
     */
    private fun loaderJarRoots(
        location: ClasspathLocation,
        jarsListed: MutableSet<Path>,
        action: (Root) -> Unit,
    ): Int {
        val loader = classLoader as? URLClassLoader ?: return 0
        var roots = 0
        for (url in loader.urLs) {
            val jar = localJar(url) ?: continue
            if (!jarsListed.add(jar)) continue
            if (listJarByPrefix(jar, location, action)) roots++
        }
        return roots
    }

    private fun localJar(url: URL): Path? {
        if (url.protocol != FILE_PROTOCOL || !url.path.endsWith(JAR_FILE_SUFFIX, ignoreCase = true)) return null
        val path =
            try {
                Path.of(url.toURI()).toAbsolutePath().normalize()
            } catch (_: URISyntaxException) {
                return null
            } catch (_: IllegalArgumentException) {
                return null
            } catch (_: java.nio.file.FileSystemNotFoundException) {
                return null
            }
        return if (Files.isRegularFile(path)) path else null
    }

    /** Lists the files of [location] in [jar] and returns whether the jar holds any entry under the location. */
    private fun listJarByPrefix(
        jar: Path,
        location: ClasspathLocation,
        action: (Root) -> Unit,
    ): Boolean {
        val prefix = location.value + "/"
        val file =
            try {
                JarFile(jar.toFile())
            } catch (_: IOException) {
                return false
            } catch (_: SecurityException) {
                return false
            }
        file.use { opened ->
            val entries = ArrayList<ResourceEntry>()
            var present = false
            val all = opened.entries()
            while (all.hasMoreElements()) {
                val entry = all.nextElement()
                val entryName = entry.name
                if (!entryName.startsWith(prefix)) continue
                present = true
                val name = entryName.substring(prefix.length)
                if (entry.isDirectory || name.isEmpty() || name.indexOf('/') >= 0) continue
                countListed(location)
                entries.add(ResourceEntry(name) { opened.getInputStream(entry) })
            }
            if (!present) return false
            entries.sortBy { it.name }
            action(Root(entries))
            return true
        }
    }

    private fun directoryRoot(
        url: URL,
        location: ClasspathLocation,
        action: (Root) -> Unit,
    ) {
        val directory =
            try {
                Path.of(url.toURI())
            } catch (_: URISyntaxException) {
                throw IllegalArgumentException("Classpath location ${render(location)} has an invalid URL")
            } catch (_: IllegalArgumentException) {
                throw IllegalArgumentException("Classpath location ${render(location)} is not a local directory")
            } catch (_: java.nio.file.FileSystemNotFoundException) {
                throw IllegalArgumentException("Classpath location ${render(location)} is not a local directory")
            }
        require(Files.isDirectory(directory)) { "Classpath location ${render(location)} is not a directory" }
        val entries = ArrayList<ResourceEntry>()
        Files.newDirectoryStream(directory).use { stream ->
            for (path in stream) {
                if (!Files.isRegularFile(path)) continue
                countListed(location)
                entries.add(ResourceEntry(path.fileName.toString()) { Files.newInputStream(path) })
            }
        }
        entries.sortBy { it.name }
        action(Root(entries))
    }

    private fun jarRoot(
        url: URL,
        location: ClasspathLocation,
        jarsListed: MutableSet<Path>,
        action: (Root) -> Unit,
    ) {
        val nested =
            try {
                NestedJarUrl.parse(url.path)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("Classpath location ${render(location)} has an unsupported nested jar URL: ${e.message}")
            }
        if (nested != null) {
            nestedRoot(url, nested, location, action)
            return
        }
        val inner = url.path.substringBefore("!/")
        require(inner.startsWith("$FILE_PROTOCOL:")) {
            "Classpath location ${render(location)} is inside a jar that is not a local file, only \"file:\" jars are supported"
        }
        localJar(URL(inner))?.let { jarsListed.add(it) }
        val connection =
            url.openConnection() as? JarURLConnection
                ?: throw IllegalArgumentException("Classpath location ${render(location)} is not a jar connection")
        connection.useCaches = false
        val entryName = connection.entryName?.removeSuffix("/")
        require(entryName == location.value) {
            "Classpath location ${render(location)} resolves to the jar entry " +
                "${(entryName ?: "").quotedForMessage(MAX_RENDERED_NAME_CHARS)}, which is a different directory"
        }
        connection.jarFile.use { jar ->
            listDirectChildren(jar, location.value + "/", location, action)
        }
    }

    private fun nestedRoot(
        url: URL,
        nested: NestedJarUrl,
        location: ClasspathLocation,
        action: (Root) -> Unit,
    ) {
        require(nested.location == location.value) {
            "Classpath location ${render(location)} resolves to the nested location " +
                "${nested.location.quotedForMessage(MAX_RENDERED_NAME_CHARS)}, which is a different directory"
        }
        val directory =
            when (nested) {
                is NestedJarUrl.JarInJar -> {
                    jarInJarRoot(url, nested, location, action)
                    return
                }

                is NestedJarUrl.Directory -> {
                    nested
                }
            }
        require(Files.isRegularFile(directory.outerJar)) {
            "Classpath location ${render(location)} is inside a jar that is not a readable local file"
        }
        val prefix = directory.directory + "/" + location.value + "/"
        JarFile(directory.outerJar.toFile()).use { jar ->
            val directoryEntry = jar.getJarEntry(directory.directory + "/")
            require(directoryEntry != null && directoryEntry.isDirectory) {
                "Classpath location ${render(location)} is inside the jar directory " +
                    "${directory.directory.quotedForMessage(MAX_RENDERED_NAME_CHARS)}, which has no entry in the jar"
            }
            listDirectChildren(jar, prefix, location, action)
        }
    }

    private fun jarInJarRoot(
        url: URL,
        nested: NestedJarUrl.JarInJar,
        location: ClasspathLocation,
        action: (Root) -> Unit,
    ) {
        require(Files.isRegularFile(nested.outerJar)) {
            "Classpath location ${render(location)} is inside a jar that is not a readable local file"
        }
        val connection =
            url.openConnection() as? JarURLConnection
                ?: throw IllegalArgumentException("Classpath location ${render(location)} is not a jar connection")
        connection.useCaches = false
        val entryName = connection.entryName?.removeSuffix("/")
        require(entryName == location.value) {
            "Classpath location ${render(location)} in the nested jar " +
                "${nested.directory.quotedForMessage(MAX_RENDERED_NAME_CHARS)} resolves to the jar entry " +
                "${(entryName ?: "").quotedForMessage(MAX_RENDERED_NAME_CHARS)}, which is a different directory"
        }
        connection.jarFile.use { jar ->
            listDirectChildren(jar, location.value + "/", location, action)
        }
    }

    private fun listDirectChildren(
        jar: JarFile,
        prefix: String,
        location: ClasspathLocation,
        action: (Root) -> Unit,
    ) {
        val entries = ArrayList<ResourceEntry>()
        val all = jar.entries()
        while (all.hasMoreElements()) {
            val entry = all.nextElement()
            val entryName = entry.name
            if (entry.isDirectory || !entryName.startsWith(prefix)) continue
            val name = entryName.substring(prefix.length)
            if (name.isEmpty() || name.indexOf('/') >= 0) continue
            countListed(location)
            entries.add(ResourceEntry(name) { jar.getInputStream(entry) })
        }
        entries.sortBy { it.name }
        action(Root(entries))
    }

    /** Keeps the class and the stack of [cause], but not its message, which may hold a path or a URL. */
    private fun ioFailure(
        what: String,
        cause: IOException,
    ): UncheckedIOException {
        val stripped = IOException(cause.javaClass.name)
        stripped.stackTrace = cause.stackTrace
        return UncheckedIOException("$what: ${cause.javaClass.simpleName}", stripped)
    }

    private fun countListed(location: ClasspathLocation) {
        listed++
        require(listed <= maxFiles) { "Classpath location ${render(location)} has more than $maxFiles files" }
    }

    private fun render(location: ClasspathLocation): String = location.value.quotedForMessage(MAX_RENDERED_NAME_CHARS)
}
