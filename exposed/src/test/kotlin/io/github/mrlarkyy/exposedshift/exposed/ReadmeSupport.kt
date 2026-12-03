package io.github.mrlarkyy.exposedshift.exposed

import java.nio.file.Files
import java.nio.file.Path

internal object ReadmeSupport {
    fun findReadme(): Path {
        var directory: Path? = Path.of("").toAbsolutePath()
        while (directory != null) {
            val candidate = directory.resolve("README.md")
            if (Files.exists(candidate)) return candidate
            directory = directory.parent
        }
        error("README.md not found above ${Path.of("").toAbsolutePath()}")
    }

    fun readme(): String = Files.readString(findReadme()).replace("\r\n", "\n")
}
