package io.github.mrlarkyy.exposedshift.exposed.lock

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.time.Duration.Companion.seconds

/** Child process of the cross-process SQLite lock test: takes the lock on the file in `args[0]`, reports it and waits until its standard input ends. */
internal object SqliteLockHolder {
    const val HELD_MARKER = "HELD"

    @JvmStatic
    fun main(args: Array<String>) {
        val database = Database.connect("jdbc:sqlite:${args[0]}", driver = "org.sqlite.JDBC")
        val lock = SqliteMigrationLock.Factory.create(database, HistoryTableName.DEFAULT)
        check(lock.acquire(10.seconds)) { "The holder process could not take the lock" }
        println(HELD_MARKER)
        System.out.flush()
        while (System.`in`.read() >= 0) {
            // The parent closing its side of the pipe, or dying, ends the stream and with it this process.
        }
    }
}
