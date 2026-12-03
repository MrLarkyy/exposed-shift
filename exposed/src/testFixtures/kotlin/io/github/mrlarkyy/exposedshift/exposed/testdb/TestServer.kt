package io.github.mrlarkyy.exposedshift.exposed.testdb

/** Which end of the supported range of a database server a [TestServer] stands for. */
public enum class ServerVersion {
    /** The oldest supported version. */
    OLDEST,

    /** The newest supported version. */
    NEWEST,
}

/**
 * A database server in a given [version], run in a container.
 *
 * The image tags are declared once in the Gradle version catalog (`db-<server>-oldest` and `db-<server>-newest`) and
 * reach the tests as the system properties `exposedShift.image.<server>.<oldest|newest>`.
 *
 * @property database the server kind; only PostgreSQL, MySQL and MariaDB run as servers.
 * @property version the end of the supported range.
 */
public data class TestServer(
    val database: TestDatabase,
    val version: ServerVersion,
) {
    init {
        require(database in SERVERS) { "$database does not run as a server; use PostgreSQL, MySQL or MariaDB" }
    }

    /** The name of the system property that holds the image tag of this server. */
    public val tagProperty: String
        get() = "exposedShift.image.${database.name.lowercase()}.${version.name.lowercase()}"

    /** The image tag from the system property; fails with [IllegalStateException] naming the property when it is unset. */
    public val tag: String
        get() = tagFrom(System::getProperty)

    /** The container image of this server. */
    public val image: String
        get() = imageFrom(System::getProperty)

    /** Resolves the image tag through [lookup], which returns the value of a system property or null. */
    public fun tagFrom(lookup: (String) -> String?): String =
        lookup(tagProperty)?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException(
                "The system property $tagProperty is not set; the build passes it from gradle/libs.versions.toml",
            )

    /** Resolves the container image through [lookup], which returns the value of a system property or null. */
    public fun imageFrom(lookup: (String) -> String?): String {
        val tag = tagFrom(lookup)
        return when (database) {
            TestDatabase.POSTGRESQL -> "postgres:$tag-alpine"
            TestDatabase.MYSQL -> "mysql:$tag"
            else -> "mariadb:$tag"
        }
    }

    override fun toString(): String =
        "${
            when (database) {
                TestDatabase.POSTGRESQL -> "PostgreSQL"
                TestDatabase.MYSQL -> "MySQL"
                else -> "MariaDB"
            }
        } ${tagFrom { System.getProperty(it) ?: "?" }}"

    public companion object {
        private val SERVERS = setOf(TestDatabase.POSTGRESQL, TestDatabase.MYSQL, TestDatabase.MARIADB)

        /** The oldest and the newest server of each of [kinds], oldest first. */
        public fun all(vararg kinds: TestDatabase): List<TestServer> =
            kinds.flatMap { kind -> ServerVersion.entries.map { TestServer(kind, it) } }
    }
}
