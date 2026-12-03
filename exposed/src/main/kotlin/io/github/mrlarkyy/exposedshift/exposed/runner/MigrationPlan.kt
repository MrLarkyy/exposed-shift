package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.exposed.registry.RegisteredMigration

/**
 * What a run has to do, decided from the registry and the history.
 *
 * @property pending the migrations to apply, in ascending version order.
 * @property skipped the registered migrations that are applied already and verified.
 * @property ignoredBelowBaseline the registered migrations whose version is not above the baseline; they are not verified.
 * @property baseline the baseline in effect, from the history or the configuration, or `null` if there is none.
 * @property baselineToRecord the baseline row to write before the first pending migration, at rank 1, or `null`.
 * @property nextRank the rank of the first pending migration; later ones follow one by one.
 */
internal data class MigrationPlan(
    val pending: List<RegisteredMigration> = emptyList(),
    val skipped: List<Migration> = emptyList(),
    val ignoredBelowBaseline: List<Migration> = emptyList(),
    val baseline: Migration? = null,
    val baselineToRecord: Migration? = null,
    val nextRank: Int = 1,
)
