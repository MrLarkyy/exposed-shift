package io.github.mrlarkyy.exposedshift.core.loader

import io.github.mrlarkyy.exposedshift.core.migration.quotedForMessage
import java.io.IOException
import java.io.UncheckedIOException
import java.net.JarURLConnection
import java.net.URISyntaxException
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path

private const val FILE_PROTOCOL = "file"
private const val JAR_PROTOCOL = "jar"

/**
 * Lists the files directly inside one classpath location. Only `ClassLoader.getResources` for that location is
 * asked, nothing else on the classpath is visited. File names are never turned into paths: a directory is listed
 * and a jar entry is opened through the entry object, so a name cannot lead outside the location.
 */
internal class ClasspathEnumerator(
    private val classLoader: ClassLoader,
    private val maxFiles: Int,
) {
    /** The files of one classpath root (a directory or a jar), sorted by name, and a text identifying the root. */
    class Root(
        val id: String,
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
                throw UncheckedIOException("Cannot look up classpath location ${render(location)}: ${e.message}", e)
            }
        var roots = 0
        while (urls.hasMoreElements()) {
            val url = urls.nextElement()
            roots++
            try {
                when (url.protocol) {
                    FILE_PROTOCOL -> {
                        directoryRoot(url, location, action)
                    }

                    JAR_PROTOCOL -> {
                        jarRoot(url, location, action)
                    }

                    else -> {
                        throw IllegalArgumentException(
                            "Classpath location ${render(location)} resolves to the unsupported protocol " +
                                "${url.protocol.quotedForMessage()}, only \"file\" and \"jar\" are supported",
                        )
                    }
                }
            } catch (e: IOException) {
                throw UncheckedIOException("Cannot read classpath location ${render(location)}: ${e.message}", e)
            }
        }
        return roots
    }

    private fun directoryRoot(
        url: URL,
        location: ClasspathLocation,
        action: (Root) -> Unit,
    ) {
        val directory =
            try {
                Path.of(url.toURI())
            } catch (e: URISyntaxException) {
                throw IllegalArgumentException("Classpath location ${render(location)} has an invalid URL: ${e.message}", e)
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
        action(Root(url.toString(), entries))
    }

    private fun jarRoot(
        url: URL,
        location: ClasspathLocation,
        action: (Root) -> Unit,
    ) {
        val inner = url.path.substringBefore("!/")
        require(inner.startsWith("$FILE_PROTOCOL:")) {
            "Classpath location ${render(location)} is inside a jar that is not a local file, only \"file:\" jars are supported"
        }
        val connection =
            url.openConnection() as? JarURLConnection
                ?: throw IllegalArgumentException("Classpath location ${render(location)} is not a jar connection")
        connection.useCaches = false
        val entryName = connection.entryName?.removeSuffix("/")
        require(entryName == location.value) {
            "Classpath location ${render(location)} resolves to the jar entry " +
                "${(entryName ?: "").quotedForMessage(MAX_RENDERED_NAME_CHARS)}, which is a different directory"
        }
        val prefix = location.value + "/"
        connection.jarFile.use { jar ->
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
            action(Root(url.toString(), entries))
        }
    }

    private fun countListed(location: ClasspathLocation) {
        listed++
        require(listed <= maxFiles) { "Classpath location ${render(location)} has more than $maxFiles files" }
    }

    private fun render(location: ClasspathLocation): String = location.value.quotedForMessage(MAX_RENDERED_NAME_CHARS)
}
