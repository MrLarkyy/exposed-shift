package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.jdbc.Database

/**
 * A database a [DriftScenarios] subclass runs the drift scenarios on.
 *
 * @property name shown as the display name of every scenario run on this target.
 * @property sqlDir the resource directory below `db/` that holds the migration sets of this database's SQL dialect.
 * @property reportsChangedDefault whether a column whose default differs between the migrations and the table is
 * reported as drift on this database; the scenario pins the answer either way.
 */
class DriftTarget(
    val name: String,
    val sqlDir: String,
    val reportsChangedDefault: Boolean,
    private val opener: () -> Database,
) {
    /** Opens a connection to a database no earlier scenario has touched. */
    fun open(): Database = opener()

    /** The classpath location of the migration set [set] for this target. */
    fun location(set: String): String = "db/$sqlDir/$set"

    override fun toString(): String = name
}
