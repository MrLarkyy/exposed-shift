package io.github.mrlarkyy.exposedshift.build

/** The coordinates a module's publication must carry. */
data class ExpectedPublication(
    val groupId: String,
    val artifactId: String,
    val version: String,
)
