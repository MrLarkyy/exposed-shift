package io.github.mrlarkyy.exposedshift.exposed.scenario

import org.jetbrains.exposed.v1.jdbc.Database

/**
 * A database a [ShiftScenarios] subclass runs the shared scenarios on.
 *
 * @property name shown as the display name of every scenario run on this target.
 * @property transactionalDdl whether the database rolls back DDL with the transaction; it selects the failure
 *   scenarios that apply and must equal the runner's view of the dialect.
 * @property serialisedRunners whether the database serialises concurrent runners through the runner lock; a target
 *   without that guarantee (for example an in-memory database shared through one cache) sets it to false and the
 *   concurrent-runners scenario skips it.
 * @property historyTablesTakeTurns whether runs with different history tables on one database wait for each other
 *   because they share one lock (a SQLite database file allows one writer); the other databases run them independently.
 */
class ScenarioTarget(
    val name: String,
    val transactionalDdl: Boolean,
    val serialisedRunners: Boolean = true,
    val historyTablesTakeTurns: Boolean = false,
    private val opener: () -> Database,
) {
    /** Opens a connection to a database no earlier scenario has touched. */
    fun open(): Database = opener()

    override fun toString(): String = name
}
