# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

- Project skeleton: the `core`, `exposed` and `testing` modules, binary compatibility
  validation, ktlint, and a continuous integration workflow.
- Supported versions: Exposed 1.0.0 to 1.6.1, Kotlin 2.3 or newer, JVM 17 or newer.
- Test lanes that run against the lowest, current and newest supported Exposed versions.
- Integration test infrastructure with containerised PostgreSQL, MySQL and MariaDB, and in-process SQLite and H2.
- Migration model in `core`: `MigrationVersion` (forms `1`, `1.2`, `2024.10.01`, numeric ordering, `1` equals
  `1.0`), `MigrationKind`, `Migration`, `MigrationSet` (ordered, rejects duplicate versions).
- Checksum algorithm v1 (public contract): SHA-256 over UTF-8 text after removing a leading BOM, converting
  CRLF and CR to LF, stripping trailing spaces and tabs per line and trailing line breaks; written as
  `v1:<hex>`.
- History table `schema_history`, layout 1 (public contract): columns `installed_rank`, `version`,
  `description`, `kind`, `checksum`, `applied_by`, `applied_at` (epoch milliseconds, UTC), `execution_time_ms` and
  `success`, with a layout marker row at `installed_rank` 0. The `core` module gains `HistoryEntry`; `exposed`
  now depends on `core`.
- Migration descriptions reject control, invisible format and line or paragraph separator characters and
  unpaired surrogates, including tag characters, so tag-sequence flag emoji are refused; error messages echo
  untrusted text escaped and cut to a short length.
- Drift check in `testing`: `SchemaDrift.check` migrates an empty database through the runner and compares it with
  Exposed tables, `SchemaDrift.compare` only compares; `SchemaDriftOptions` ignores tables and columns and names the
  history table; `SchemaDriftReport.assertNoDrift()` throws `AssertionError`. `testing` now depends on
  `exposed-migration-jdbc`.
- `sql(...)` and `SqlResourceLoader` read the application's own classes in a Spring Boot executable jar
  (`jar:file:app.jar!/BOOT-INF/classes!/...` and `jar:nested:` URLs; tested with generated jars and a fake class
  loader, not a real Spring Boot launcher); a location that a jar in `BOOT-INF/lib` also has still fails the whole
  load, now with an error that suggests an application-specific directory.

### Added (Runner)

- `Shift.configure(database, registry) { ... }.migrate()` in `exposed` applies pending migrations in version order,
  each in its own transaction together with its history row, and returns a `ShiftResult` (`applied`, `skipped`,
  `ignoredBelowBaseline`, `baseline`, `baselineRecorded`, `duration`). `ShiftConfigBuilder` sets `historyTable`
  (default `schema_history`) and `appliedBy` (default `exposed-shift`).
- Validation before any migration runs: checksum, kind and description of applied migrations, downgrade, missing
  and out-of-order migrations, and an inconsistent baseline (two baseline rows, a baseline that is not the first
  migration row, a failed baseline row), reported as `MigrationValidationException`. A history table that cannot be
  read (missing or unknown layout marker, invalid values, too many rows) fails with `IllegalStateException`.
- A failing migration, also one that throws an `Error`, runs once, stops the run with `MigrationFailedException` and
  leaves a history row with `success = false`; the message says whether changes made before the failure may stay.
  `VirtualMachineError` is rethrown untouched.
- `ShiftException` is an abstract class with no public constructor.
- `migrate()` inside a transaction, unsupported database systems and SQLite (not supported yet) fail with
  `IllegalStateException`. Error messages never contain the JDBC URL.

### Added (Baseline)

- `ShiftConfigBuilder.baseline(version, description)` records a baseline row on a database without history and
  ignores migrations up to that version. A baseline already in the history is honoured; a baseline row whose
  checksum does not match its version and description is refused as corrupt history.
- `MigrationKind.BASELINE`, a new value of the `kind` column in layout 1; the layout number is unchanged and an
  older reader fails loudly on it. The checksum of a baseline row is
  `MigrationChecksum.ofText("baseline\n<version>\n<description>")`, a stable contract.

### Added (Migration loading)

- `MigrationRegistry` and `MigrationRegistryBuilder` in `exposed`: an explicit registry of Kotlin migrations
  (`kotlin(version, description) { ... }`, body `JdbcTransaction.() -> Unit`) and SQL migrations, with no classpath
  scanning or reflection. Versions must be unique across sources. `exposed` depends on `core` and exposes its
  types in its public API.
- `SqlResourceLoader`, `SqlResourceLimits` and `SqlMigration` in `core`: SQL files from one named classpath
  location (`file:` and `jar:`; nested jar URLs are rejected with an error), named `V<version>__<description>.sql`, read as
  strict UTF-8 with limits on file size (1 MiB), file count (10,000), name length (255) and total size (64 MiB).
  Errors name the offending file.
- Stored-data contracts: the SQL file name pattern, and the checksum of a Kotlin migration,
  `MigrationChecksum.ofText("kotlin\n<version>\n<description>")`.
