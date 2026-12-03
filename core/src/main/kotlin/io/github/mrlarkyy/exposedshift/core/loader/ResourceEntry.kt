package io.github.mrlarkyy.exposedshift.core.loader

import java.io.InputStream

/** One file directly inside a classpath location: its plain file name and a way to open its content. */
internal class ResourceEntry(
    val name: String,
    private val opener: () -> InputStream,
) {
    fun open(): InputStream = opener()
}
