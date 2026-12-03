package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.migration.Migration
import java.time.Duration

/**
 * The report of one [Shift.migrate] run. Instances are immutable and thread-safe; the lists cannot be changed.
 *
 * ```
 * val result = shift.migrate()
 * println("Applied ${result.applied.size} migrations in ${result.duration.toMillis()} ms")
 * ```
 *
 * @property applied the migrations this run applied, in the order they ran.
 * @property skipped the registered migrations that were applied by an earlier run and still match.
 * @property ignoredBelowBaseline the registered migrations whose version is not above the baseline; they are
 *   neither run nor verified.
 * @property baseline the baseline in effect, from the history table or the configuration, or `null` if there is none.
 * @property baselineRecorded whether this run wrote the baseline row to the history table.
 * @property duration how long the run took.
 */
public class ShiftResult internal constructor(
    public val applied: List<Migration>,
    public val skipped: List<Migration>,
    public val ignoredBelowBaseline: List<Migration>,
    public val baseline: Migration?,
    public val baselineRecorded: Boolean,
    public val duration: Duration,
) {
    override fun toString(): String =
        "ShiftResult(applied=${applied.size}, skipped=${skipped.size}, ignoredBelowBaseline=${ignoredBelowBaseline.size}, " +
            "baseline=${baseline?.version}, baselineRecorded=$baselineRecorded, duration=$duration)"
}
