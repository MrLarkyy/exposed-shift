# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [0.2.0] - 2026-12-07

Upgrading from 0.1.0: the drift check is stricter, and a drift test that passed before can fail. Read the entries
marked Behavioral below. Most failures need a change in the test setup: remove or correct an `ignoreTables`,
`ignoreColumns` or `ignoreColumnTypes` entry that matches nothing; use a new database or schema when a declared table
already exists in another one; attach SQLite databases on every connection. Some are real drift that the old check
missed, and need a change in a migration: on PostgreSQL and H2 a column must be named as Exposed writes it (see the
entry on column case below), and a table or column that was hidden by a look-alike (another schema, a dotted name, a
name with `_` or `%`) is now reported as unexpected or missing. The `schema_history` layout, the checksums and the
public API apart from the added `ignoreColumnTypes` are unchanged.

### Added

- `SchemaDriftOptions.ignoreColumnTypes("table.column")`: on SQLite it hides only the changed type line of a column
  (including the line of an auto increment column that is not an `INTEGER PRIMARY KEY` rowid alias, which can hide a
  key that generates no id), and on PostgreSQL it removes the type part of the `ALTER COLUMN` statement for that
  column; default and nullability are still compared. It has no effect on MySQL, MariaDB and H2, where Exposed restates
  the whole column. Additive.

### Changed

- `SchemaDrift.check` refuses a database in which a declared table already exists in another schema, on PostgreSQL,
  MySQL, MariaDB and H2 (another database on MySQL and MariaDB), as it already did for an attached SQLite database.
  Such a database used to be migrated and checked. Use a new database or schema first; `ignoreTables` also lets it
  pass, but an ignored table is not compared and the entry matches by name only.
  Behavioral.
- On SQLite the drift check compares a declared table of an attached database (`Table("attached.items")`) with that
  database. Such a table was reported as missing, or compared with the table of the same name in `main`. A live table
  of `main` with the same name is now reported as unexpected unless it is declared too, and no Exposed statements are
  listed for an attached table, because Exposed reads only `main` and `temp`. Attach the database on every connection,
  for example in `setupConnection`. Behavioral.
- `SchemaDrift.check` and `compare` throw `IllegalArgumentException` for an `ignoreTables`, `ignoreColumns` or
  `ignoreColumnTypes` entry that matches nothing, and name every such entry. A drift test with a stale, renamed,
  dropped or misspelt entry now fails: correct or remove it. `ignoreColumnTypes` on a column the tables do not declare
  had no effect before and is now refused. Behavioral.
- The drift check compares a column or table declared with a quoted name (`varchar("\"Title\"", 50)`) by its name
  without quotes, so it is no longer reported as both missing and unexpected, and an ignore entry for it matches.
  Quoted names with spaces in statements are matched too. A column name with a dot (`"x.b"`) is a column of its
  own, never the column `b`; ignore it as `table.x.b`. On MySQL and MariaDB a column declared with backticks in its
  name is not reported, but Exposed still proposes to add and drop it, so those statements stay in the report. A
  declared table that the database has only (on PostgreSQL and H2) under a name in another case now fails with an
  error that names it. Bugfix.
- On PostgreSQL and H2 a declared column must have exactly the name Exposed writes into its SQL: a name Exposed
  quotes (a mixed-case name such as `firstName`, or a keyword such as `name` on H2) as written, and any other name in
  the case the database folds it to (`firstname` on PostgreSQL, `FIRSTNAME` on H2). A column in another case, such as
  a migration that creates `firstName` unquoted or `firstname` quoted as `"FirstName"`, is one every query of Exposed
  fails on; the drift check used to pass it by comparing names without regard to case and now reports the declared
  column as missing and the live one as unexpected. A missing column is listed under the name Exposed writes. Write
  the name in the migration as Exposed does, or ignore the column with `ignoreColumns`. MySQL, MariaDB, SQLite and H2 with `CASE_INSENSITIVE_IDENTIFIERS=TRUE` still compare column names without regard to
  case. A mixed-case table declared unquoted (`Table("Items")`) is read by Exposed as `items`; declare it quoted.
  Behavioral.
- Live columns that differ only in case (`firstname` beside `"firstName"` or `"FirstName"`) are no longer merged by the
  drift check: the one with the exact name is the declared column, and the other one is reported as unexpected,
  whichever was created first. A table with no columns (possible on PostgreSQL and H2) is reported with every declared
  column missing, and its statements are left out. Bugfix.
- `SchemaDriftOptions.ignoreTables("\"my.table\"")` is accepted for a table whose name contains a dot, and
  `ignoreColumns("\"my.table\".note")` names a column of that table. `ignoreTables("my.table")` still throws
  `IllegalArgumentException`. Additive.

### Fixed

- The drift check no longer reports a declared table in another schema as missing when it exists there; it compares
  it with that schema.
- Live columns are read by the exact table name, so a table whose name contains `_` or `%` is no longer compared with
  the columns of a look-alike table, and Exposed's `DROP COLUMN` statements for such columns are left out. Behavioral.
- On MySQL and MariaDB a declared table name wrapped in backticks is compared by its live columns; Exposed cannot
  read such a table, so no statements are listed for it. A declared table in another schema no longer hides a table of
  the same name in the current schema from the unexpected tables. Behavioral.
- A table declared with a dot inside quotes (`Table("\"my.table\"")`) is compared as the table `my.table` instead of
  being reported as missing, and a live table `table` and a live table `my.table` no longer hide each other from the
  unexpected tables. The same holds for the column changes of SQLite. A quoted `DROP COLUMN` statement for a
  look-alike table is filtered like the unquoted one. Behavioral.

## [0.1.0] - 2026-12-07

### Added

**Drift check**

- `SchemaDriftReport.changedDefaults`, `changedTypes` and `changedNullability`: read-only lists with one line per
  column (`"table.column": database ..., tables ...`), empty on databases other than SQLite. Additive.

**Project and releases**

- Maven publications `gg.aquatic:exposed-shift-core`, `-exposed` and `-testing` with POM metadata, sources
  and javadoc jars and the LICENSE; signed when the signing environment variables are set. A manually started
  Release workflow stages signed artifacts and uploads them to the Central Portal for review. First published as 0.1.0.
- Project skeleton: the `core`, `exposed` and `testing` modules, binary compatibility
  validation, ktlint, and a continuous integration workflow.
- Supported versions: Exposed 1.0.0 to 1.6.1, Kotlin 2.3 or newer, JVM 17 or newer.
- Test tasks that run against the lowest, current and newest supported Exposed versions.
- Integration test infrastructure with containerised PostgreSQL, MySQL and MariaDB, and in-process SQLite and H2.
- Supported databases: PostgreSQL 13 to 19, MySQL 5.7 to 9.7 and MariaDB 10.6 to 12.3, tested at both ends of each
  range on the lowest, current and newest supported Exposed version; the build checks the README table against the tested versions.
- Runner scenarios (ordering, checksums, downgrade, baseline, concurrent runners, failed migrations, `repair`) shared
  by PostgreSQL, MySQL and MariaDB at the oldest and newest supported version.
- The schema drift check is tested on the oldest and newest PostgreSQL, MySQL and MariaDB on the lowest, current and
  newest supported Exposed version: a matching schema is reported clean, and a missing table, column, unique index or foreign key is reported.
- The drift check is tested with a column whose default value differs from the table: it is reported on H2,
  PostgreSQL, MySQL and MariaDB, and on SQLite by the comparison of the drift check.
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
**Runner**

- `Shift.configure(database, registry) { ... }.migrate()` in `exposed` applies pending migrations in version order,
  each in its own transaction (on PostgreSQL together with its history row; on H2, MySQL and MariaDB the row is
  written first and set to successful afterwards), and returns a `ShiftResult` (`applied`, `skipped`,
  `ignoredBelowBaseline`, `baseline`, `baselineRecorded`, `duration`). `ShiftConfigBuilder` sets `historyTable`
  (default `schema_history`) and `appliedBy` (default `exposed-shift`).
- Validation before any migration runs: checksum, kind and description of applied migrations, downgrade, missing
  and out-of-order migrations, and an inconsistent baseline (two baseline rows, a baseline that is not the first
  migration row, a failed baseline row), reported as `MigrationValidationException`. A history table that cannot be
  read (missing or unknown layout marker, invalid values, too many rows) fails with `IllegalStateException`.
- A failing migration, also one that throws an `Error`, runs once and stops the run with
  `MigrationFailedException`; the message says whether changes made before the failure may stay. On H2, MySQL and
  MariaDB it leaves a history row with `success = false` that blocks the next run (see Dirty state);
  `VirtualMachineError` is rethrown untouched.
- `ShiftException` is an abstract class with no public constructor.
- `migrate()` inside a transaction and unsupported database systems fail with
  `IllegalStateException`. Error messages never contain the JDBC URL.

**Baseline**

- `ShiftConfigBuilder.baseline(version, description)` records a baseline row on a database without history and
  ignores migrations up to that version. A baseline already in the history is honoured; a baseline row whose
  checksum does not match its version and description is refused as corrupt history.
- `MigrationKind.BASELINE`, a new value of the `kind` column in layout 1; the layout number is unchanged and an
  older reader fails loudly on it. The checksum of a baseline row is
  `MigrationChecksum.ofText("baseline\n<version>\n<description>")`, a stable contract.

**Migration loading**

- `MigrationRegistry` and `MigrationRegistryBuilder` in `exposed`: an explicit registry of Kotlin migrations
  (`kotlin(version, description) { ... }`, body `JdbcTransaction.() -> Unit`) and SQL migrations, with no classpath
  scanning or reflection. Versions must be unique across sources. `exposed` depends on `core` and exposes its
  types in its public API.
- `SqlResourceLoader`, `SqlResourceLimits` and `SqlMigration` in `core`: SQL files from one named classpath
  location (`file:` and `jar:`; a jar nested more than one level deep is rejected with an error), named `V<version>__<description>.sql`, read as
  strict UTF-8 with limits on file size (1 MiB), file count (10,000), name length (255) and total size (64 MiB).
  Errors name the offending file.
- `sql(...)` and `SqlResourceLoader` read migrations in a Spring Boot executable jar: the application's own classes
  (`jar:file:app.jar!/BOOT-INF/classes!/...` and `jar:nested:` URLs) and dependency jars in `BOOT-INF/lib` (both URL
  forms), from a local outer jar with the same limits and nothing extracted. A location present in several roots is
  merged; the same file name or version in two roots is an error. The `jar:nested:` form is tested with a real Spring
  Boot 4.0 launcher (`samples/spring-boot`); the older `jar:file:...!/BOOT-INF/lib/x.jar!/` form only with generated
  jars. A jar nested more than one level deep is not read, and neither is a Spring Boot jar or a `BOOT-INF/lib`
  dependency jar without directory entries (a local jar that a `URLClassLoader` names itself is searched by prefix).
- Stored-data contracts: the SQL file name pattern, and the checksum of a Kotlin migration,
  `MigrationChecksum.ofText("kotlin\n<version>\n<description>")`.

**History table in another schema**

- The history table may be schema-qualified (`schema.table`) on PostgreSQL, MySQL and MariaDB (the database) and H2;
  the table, its migration lock and the H2 lock table use that schema. SQLite refuses a qualified name with an
  `IllegalStateException` when `migrate` or `repair` starts. H2 does the same for a qualified name whose table part is
  a keyword that H2 folds differently (such as `public.order`); quote or rename the table. `SchemaDrift` options
  accept the qualified name too.
  Unqualified names, lock keys and the `schema_history` layout are unchanged.

**Locking**

- `Shift.migrate()` and `Shift.repair()` hold one migration lock for the whole run, taken before the history is
  read. `ShiftConfigBuilder.lockTimeout`, a `java.time.Duration` (default 5 minutes, above 0 and at most 24 hours) sets how long a run
  waits; a timeout, or an interrupt while waiting, fails with the new `MigrationLockException` (`timeout`, a `java.time.Duration`) and
  changes nothing. Error messages never contain the JDBC URL.
- PostgreSQL runs take a session-level advisory lock and MySQL and MariaDB runs take a named lock (`GET_LOCK`), so
  concurrent runners on the same history table exclude each other. The key or name comes from the current schema or
  database and the history table name and is fixed across versions. Each run opens one extra connection of its own
  for the lock, so the connection pool needs one lock connection per running `migrate()` or `repair()` plus one
  connection for the run's transactions; with too few connections the run fails with a pool timeout. The run checks the lock before the baseline row, before each migration and before `repair` removes rows;
  a lock lost earlier stops the run with `MigrationLockException` and migrations applied before stay applied, a lock
  lost while a migration runs is noticed after it finishes. PgBouncer in transaction or statement pooling
  mode is not supported.

**SQLite and H2**

- The runner accepts SQLite. A SQL migration with several statements applies all of them in the migration's
  transaction together with its history row; a failing statement rolls back the whole migration.
- SQLite migration lock: an exclusive transaction on the file `<database file>-shift.lock` next to the database.
  In-memory and temporary databases get no lock.
- H2 migration lock: a row lock on the table `<history table>_lock`, created by `migrate()` and `repair()`; the
  connection pool needs one lock connection per running run plus one for the run's transactions, and H2 must be 2.2.220 or newer. The run checks the SQLite and H2
  locks at the same points as the other locks and stops with `MigrationLockException` when one was lost.
- `SchemaDrift.check` works on SQLite and ignores the H2 lock table when it is not declared as an Exposed table.
- Declared database versions: H2 2.2.220 to 2.5.252 and sqlite-jdbc 3.50.1.0 to 3.54.1.0, with a test task
  (`testEmbeddedLowest`) that runs the unit tests against the oldest drivers.
- Migration scenarios run on a SQLite file, a shared-cache in-memory SQLite database, H2 in memory and an H2 file
  database. The concurrent runners scenario is skipped on in-memory SQLite, which has no migration lock.
- Guidance (now in `docs/supported-versions.md`) for in-memory SQLite (a plain `:memory:` URL gives each connection its own database; use a
  single-connection pool or a shared-cache database) and for the SQLite DDL limits: limited `ALTER TABLE` (rebuild the
  table in one migration), `PRAGMA foreign_keys` without effect inside a migration, and `VACUUM` refused.
- A `Database` shared by several threads can be migrated from all of them where a migration lock exists: the lock
  serialises the runs. A SQLite database without a file (plain or shared-cache in-memory) has no lock, and
  concurrent runs there are not supported.

**Continuous integration**

- A scheduled workflow checks the newest Exposed 1.x release against the test suite every week, and the opt-in
  Gradle property `-PexposedCandidate=<1.x.y>` runs the candidate test tasks against one given version.

**Dirty state**

- `Shift.repair(version)` removes the failed history rows of one version, takes the migration lock, fails with
  `IllegalArgumentException` for an invalid version or a version without a failed row, and with
  `IllegalStateException` inside a transaction.

**Migrations outside a transaction**

- The header directive `-- shift:no-transaction` in a SQL file and `MigrationRegistryBuilder.kotlinWithoutTransaction`
  run a migration with autocommit on, so statements such as `CREATE INDEX CONCURRENTLY` and `VACUUM` work on
  PostgreSQL and SQLite. Additive: the checksum of every existing SQL file and of `kotlin(...)` is unchanged;
  `kotlinWithoutTransaction` adds `\nno-transaction` to the identity text.

**Reading failures and the history**

- `MigrationValidationException.reason`, a sealed `MigrationValidationReason` (`FailedMigration`,
  `ChecksumMismatch`, `DescriptionChanged`, `KindChanged`, `NewerApplied`, `MissingMigration`, `OutOfOrder`,
  `BaselineConflict`, `CorruptHistory`), each with the `version` it concerns, so code can react without reading the
  message; `MigrationValidationException.version` is the same value.
- `Shift.history()` returns the rows of the history table without the layout marker row, `Shift.failedVersions()` the
  versions of failed rows; both read without the migration lock and create nothing.
- `MigrationFailedException.fileName` and `line`: the name of the SQL file and the 1-based line where the failing
  statement starts, when it is known: on MySQL and MariaDB (the statements run one by one) except for a file that
  creates a stored program, on PostgreSQL and H2 when the position the database reports can be mapped to one statement; `null` otherwise, always on SQLite and
  for a Kotlin migration. The message says `statement at line N`. Neither value is a path.
- `sqliteLockConnection` option: opens the SQLite lock file with your own function when `DriverManager` has no SQLite
  driver, for example after a host deregistered the JDBC drivers.

**Documentation and performance**

- User documentation under `docs/`: getting started, writing migrations, configuration, locking and dirty state,
  baseline, drift testing, supported versions and troubleshooting, with an index in `docs/README.md`. The README is
  now a short overview that links to these pages.
- Community files: a code of conduct, a security policy, issue templates for bug reports and feature requests, and a
  pull request template. CONTRIBUTING describes the tested databases, Testcontainers and Docker, issues and pull requests.
- A quick start in the README, and `docs/performance.md` (the performance section moved there from the README) with the time budgets, numbers
  measured on one machine and the allocation notes. The README examples are run by tests, which fail when an example
  and its test differ.
- Contributors: JMH benchmarks for checksum, loading, set building, registry building and the no-op run, with
  budgets in `core/src/jmh/budgets.json` and `exposed/src/jmh/budgets.json`, started with
  `./gradlew :core:jmh :exposed:jmh`.

### Changed

**Drift check**

- On SQLite the drift check now reports a column whose default differs from the table, or that has a default on one
  side only, as `Changed column defaults` with the table and column. `SchemaDriftReport.isClean` is `false` for it, so a
  drift test that passed before can fail; defaults that are written differently but mean the same are not reported, and
  `ignoreColumns("table.column")` hides a column. Other databases are unchanged.
- On SQLite the drift check also reports a column whose type has another affinity than the table's
  (`Changed column types`) and a column whose NOT NULL differs (`Changed column nullability`). `isClean` is `false`
  for both, so a drift test that passed before can fail. Types that SQLite stores alike (`INT`, `BIGINT`, `NUMERIC`,
  `BOOLEAN`, `DECIMAL`; different lengths) and a migration column `INTEGER PRIMARY KEY` without NOT NULL are not
  reported. An auto increment key that is not an `INTEGER PRIMARY KEY` rowid alias in the migration (`BIGINT PRIMARY
  KEY`) is reported as a changed type. `ignoreColumns("table.column")` hides all three kinds of line. Other databases
  are unchanged.

**Locking**

- Several `Shift` instances with different history tables on one `Database` are supported: PostgreSQL, MySQL, MariaDB
  and H2 run them independently, SQLite takes turns (one lock per database file, as SQLite allows one writer per
  file). Shift's own table-name-cache work is serialised per `Database`. A run whose Kotlin migrations call Exposed
  schema APIs (`SchemaUtils`, `Table.exists`) must still not overlap with any other run on the same `Database`; on H2,
  MySQL and MariaDB the failed run leaves a failed history row that needs `repair()`. See
  [Threads and connections](docs/locking-and-dirty-state.md#threads-and-connections). API impact: behavioural only,
  a relaxed limitation; no signature changes.
- The connection pool needs one lock connection per running `migrate()` or `repair()` plus one connection for the
  run's transactions.

**Dirty state**

- A history row with `success = false` now means "started and not finished": every run is refused with
  `MigrationValidationException` (version, description, rank, time, who applied it), also for a version the registry
  does not know, until `repair` removes the row. The layout stays 1.
- On H2, MySQL and MariaDB a migration writes its row (`success = false`) before the body and sets it to
  successful afterwards. PostgreSQL writes no row for a failed migration: its changes are rolled back and the next
  run retries.

**Migrations outside a transaction**

- Behavioral: a migration that opts out of the transaction leaves a failed history row on every database, as H2,
  MySQL and MariaDB do for every migration, and the next run is refused until `repair`.
- Behavioral: a SQL file whose header has an unknown `-- shift:` name, or that has a `-- shift:` line after its first
  statement, or that writes `--shift:` without an ASCII space, tab or control character after `--` (a non-ASCII space
  such as U+00A0 does not count), is rejected when the registry is built. Before, such a line was an ordinary comment.

**SQL files on MySQL and MariaDB**

- A SQL file with several statements is split at its semicolons (quotes, comments and executable comments are
  understood) and sent one statement at a time, so the JDBC URL no longer needs `allowMultiQueries=true`. A file that
  creates a stored program (or alters an event, or is a MariaDB compound statement such as `BEGIN NOT ATOMIC` or `IF`) together with other
  statements is still sent as one text and needs the flag, unless it uses `DELIMITER` (next entry). The checksum is
  unchanged.
- MySQL and MariaDB files, with or without `DELIMITER`: a `*/` inside a quoted string or name in an executable
  comment (`/*! … */`, `/*M! … */`) no longer ends the comment, so such a file may split differently than before.
- The `mysql` client command `DELIMITER` in a SQL file: the file is split exactly at the active delimiter, so a
  stored program with semicolons in its body runs as one statement without `allowMultiQueries`, next to other
  statements. A malformed command, an unclosed string, quoted name or comment, or more than 100,000 statements refuses
  the file before anything runs, naming the line. The checksum still covers the whole file.

**Locking and history table**

- A `migrate()` with nothing to apply takes no migration lock and runs one transaction; a run with pending
  migrations reads the history again under the lock. A run with nothing to apply does not wait for a run in
  progress, so it no longer fails with `MigrationLockException` while another run holds the lock. On PostgreSQL and
  H2 it reads the history table of the current schema; on a `Database` with a `defaultSchema` a run always takes the lock.
- A lock connection failure names the class of its cause next to the SQLState.
- On MySQL and MariaDB a new history table is created with `CHARACTER SET utf8mb4 COLLATE utf8mb4_bin`, so
  descriptions outside the database character set are stored. Existing history tables are not altered; layout 1 and
  the checksums are unchanged.

### Fixed

- `sql(...)` and `SqlResourceLoader` find the migrations of a jar that has no directory entries, such as the jar of a
  Spigot or Paper plugin built by some packaging tools.
- No exception message of the loader contains a URL or a file path any more: a duplicate migration file is reported by
  its version and its name, so a log of a server does not show where the application is installed. A jar inside a
  remote or otherwise non-`file:` jar is refused without naming its location. The jars of the parents of the class
  loader are not searched for such a jar.
- `Shift.repair` and the history table creation no longer rely on Exposed's per-`Database` table name cache: a
  runner whose `Database` looked for the history table before another runner created it (and left a failed row) now
  finds the table instead of refusing with "no failed row".
- `Shift.migrate` clears Exposed's cached table names of its `Database` after migrations ran, also after a failed
  one: `Table.exists()`, `SchemaUtils.create` and `SchemaDrift.compare` on the same `Database` no longer miss a
  table a migration created. `SchemaDrift.check` and `SchemaDrift.compare` clear the cache before they list the
  tables, so a table created as SQL text or through another `Database` object is seen.

[Unreleased]: https://github.com/MrLarkyy/exposed-shift/compare/v0.2.0...main
[0.2.0]: https://github.com/MrLarkyy/exposed-shift/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/MrLarkyy/exposed-shift/releases/tag/v0.1.0
