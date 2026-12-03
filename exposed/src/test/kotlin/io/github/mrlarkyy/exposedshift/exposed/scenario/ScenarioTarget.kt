package io.github.mrlarkyy.exposedshift.exposed.scenario

import org.jetbrains.exposed.v1.jdbc.Database

/**
 * A database a [ShiftScenarios] subclass runs the shared scenarios on.
 *
 * @property name shown as the display name of every scenario run on this target.
 * @property transactionalDdl whether the database rolls back DDL with the transaction; it selects the failure
 *   scenarios that apply and must equal the runner's view of the dialect.
 */
class ScenarioTarget(
    val name: String,
    val transactionalDdl: Boolean,
    private val opener: () -> Database,
) {
    /** Opens a connection to a database no earlier scenario has touched. */
    fun open(): Database = opener()

    override fun toString(): String = name
}
