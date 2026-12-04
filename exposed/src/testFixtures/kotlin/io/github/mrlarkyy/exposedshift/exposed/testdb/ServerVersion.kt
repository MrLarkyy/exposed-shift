package io.github.mrlarkyy.exposedshift.exposed.testdb

/** Which end of the supported range of a database server a [TestServer] stands for. */
public enum class ServerVersion {
    /** The oldest supported version. */
    OLDEST,

    /** The newest supported version. */
    NEWEST,
}
