package io.github.mrlarkyy.exposedshift.core.loader

import java.io.File
import java.net.JarURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import java.util.jar.JarFile

/**
 * Stands in for the URL handler of a Spring Boot launcher: it keeps a `jar:` URL as it is and answers
 * `openConnection` with a [JarURLConnection] over [innerJar], the jar nested in the application jar, and counts
 * the connections it opened and the jar files closed.
 *
 * @param entryNameOf the entry the connection reports for the path of the URL; by default the text after the last `!/`.
 */
internal class FakeLauncherHandler(
    private val innerJar: Path,
    private val entryNameOf: (String) -> String? = { it.substringAfterLast("!/") },
) : URLStreamHandler() {
    val opened = AtomicInteger()
    val closed = AtomicInteger()

    override fun openConnection(url: URL): URLConnection {
        opened.incrementAndGet()
        return Connection(url.path)
    }

    override fun parseURL(
        url: URL,
        spec: String,
        start: Int,
        limit: Int,
    ) {
        setURL(url, "jar", null, -1, null, null, spec.substring(start, limit), null, null)
    }

    private inner class Connection(
        private val path: String,
    ) : JarURLConnection(URL("jar:file:/placeholder.jar!/")) {
        override fun getEntryName(): String? = entryNameOf(path)

        override fun getJarFile(): JarFile = CountingJarFile(innerJar.toFile(), closed)

        override fun connect() = Unit
    }

    private class CountingJarFile(
        file: File,
        private val closed: AtomicInteger,
    ) : JarFile(file) {
        override fun close() {
            closed.incrementAndGet()
            super.close()
        }
    }
}
