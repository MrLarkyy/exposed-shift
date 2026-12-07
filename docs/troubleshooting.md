# Troubleshooting

Each entry gives the symptom, the cause and the page with the detail. Messages are quoted in part; the exact text can
differ in the names and numbers it contains.

## MigrationValidationException

The exception has a `reason` for code that must react without reading the message: a `MigrationValidationReason`
(`FailedMigration`, `ChecksumMismatch`, `DescriptionChanged`, `KindChanged`, `NewerApplied`, `MissingMigration`,
`OutOfOrder`, `BaselineConflict` or `CorruptHistory`), each with the `version` it concerns; `exception.version` is the
same value. The messages below are for people and may change; the reason types are stable, but a later version may add a type, so a `when` over them needs an `else`.

Thrown by `migrate()` before anything is applied; nothing is changed. The exception names the version.

| Message starts or contains                                                    | Cause                                                                           | Detail |
|-------------------------------------------------------------------------------|---------------------------------------------------------------------------------|--------|
| `was changed after it was applied`                                            | The text of an applied SQL migration no longer has the checksum in the history  | [Validation rules](writing-migrations.md#validation-rules) |
| `The description of applied migration ... changed`                            | The description of an applied migration differs from the registered one         | [Validation rules](writing-migrations.md#validation-rules) |
| `newer than the newest registered migration` and `(downgrade)`                | The database is newer than the application                                      | [Validation rules](writing-migrations.md#validation-rules) |
| `is not registered; a migration is missing from the application`              | The history holds a version below the newest one that the registry lacks        | [Validation rules](writing-migrations.md#validation-rules) |
| `is older than the highest applied migration`                                 | A new migration has a lower version than one already applied (out of order)     | [Validation rules](writing-migrations.md#validation-rules) |
| `did not finish` and `is still marked as failed`                              | An earlier migration failed half-way on H2, MySQL or MariaDB                    | [Recovering from a failed migration](locking-and-dirty-state.md#recovering-from-a-failed-migration) |
| `was applied as ..., but is registered as ...`                                | An applied migration was registered with another kind (for example SQL instead of Kotlin) | [Validation rules](writing-migrations.md#validation-rules) |
| `Baseline ... is recorded in the history, but baseline ... is configured`     | The configured baseline version differs from the one recorded in the history    | [Baseline](baseline.md) |
| `baseline` in the message                                                     | A baseline was configured for a history that already has migrations, or the baseline row is not the first row or not unique | [Baseline](baseline.md) |

A migration whose checksum changed must not be edited after it was applied: add a new version instead.

## MigrationFailedException

Two cases look alike; read the message.

**The migration threw.** The message names the version, description, kind (and the resource for a SQL file), the
database and the run time, and says whether the changes were rolled back. On PostgreSQL and SQLite the next run
retries. On H2, MySQL and MariaDB the next run is refused until you check the database and call `repair`; see
[Failure behaviour](locking-and-dirty-state.md#failure-behaviour). The cause of the exception is the original error. For a SQL file, `fileName` and `line` (the line where the
failing statement starts) are on the exception and the message says `statement at line N`; they hold no path. `line`
is exact on MySQL and MariaDB (the statements run one by one) except for a file that creates a stored program; on
PostgreSQL and H2 it is `null` when the position the database reports cannot be mapped to one statement, and it is
always `null` on SQLite.

**The migration was not started.** The message says `was NOT started`, with either `its history row could not be written, so
the migration code did not run` or the reason a SQL file was refused before it ran (for example a malformed `DELIMITER` command on
MySQL or MariaDB, with `line n` in the message). No failed row is left, the next run is not refused and `repair` has nothing to remove
(it throws `IllegalArgumentException`). Fix the cause in the exception (see the last cause below) and run again.

Common causes of a failure of the first kind:

- A SQL file on MySQL or MariaDB that creates a stored program together with other statements, without
  `allowMultiQueries=true` in the JDBC URL and without the `DELIMITER` command. See
  [MySQL and MariaDB](writing-migrations.md#mysql-and-mariadb).
- A SQL file on MySQL or MariaDB that uses `DELIMITER` wrongly is refused before it runs (`was NOT started`, with
  `line n`): the delimiter is missing, longer than 15 characters, a lone `/` or `-`, or holds a letter, digit, blank,
  quote, backslash or comment start; the command is in the middle of a line or glued to the delimiter
  (`DELIMITER;`); the command line holds a lone carriage return; a string, quoted name or comment is never closed; or
  the file has more than 100,000 statements. Fix the line named and run again.
- `CREATE INDEX CONCURRENTLY` or `VACUUM` on PostgreSQL, which cannot run inside a transaction. Opt the migration out
  of the transaction. See [PostgreSQL](writing-migrations.md#postgresql).
- `VACUUM` in a transactional migration, or a `DROP COLUMN`, that SQLite refuses. See
  [SQLite](writing-migrations.md#sqlite).

Cause of the second kind:

- A description or `appliedBy` with characters outside the character set of an old history table on MySQL or MariaDB
  under a strict `sql_mode`. See
  [Character set on MySQL and MariaDB](configuration.md#character-set-on-mysql-and-mariadb).

## A failed `CREATE INDEX CONCURRENTLY` on PostgreSQL

A migration that opted out of the transaction and fails in `CREATE INDEX CONCURRENTLY`, for example `CREATE UNIQUE
INDEX CONCURRENTLY` over duplicate rows, leaves an index marked `INVALID` and a history row with `success = false`.
PostgreSQL does not remove the index. Before you call `repair`, drop it (`DROP INDEX <name>`), fix the data and then
run `Shift.repair("<version>")`; otherwise the rerun fails because the index name exists. See
[Recovering from a failed migration](locking-and-dirty-state.md#recovering-from-a-failed-migration).

## MigrationLockException

| Message starts or contains                                  | Cause                                                                                      |
|-------------------------------------------------------------|--------------------------------------------------------------------------------------------|
| `Could not acquire the migration lock`                      | Another run holds the lock for longer than `lockTimeout`; wait for it or raise the timeout |
| `Interrupted while waiting for the migration lock`          | The thread was interrupted while it waited; its interrupt flag is set again                |
| `The migration lock ... was lost during the run`            | The lock connection dropped; the migrations applied before stay applied                    |

Details, including the lock of each database, are in [Locking](locking-and-dirty-state.md#locking).

- A pool of size one fails with a pool timeout, not with `MigrationLockException`: PostgreSQL, MySQL, MariaDB and H2
  need a second connection for the lock. See [Threads and connections](locking-and-dirty-state.md#threads-and-connections).
- PgBouncer in transaction or statement pooling mode is not supported; connect the runner directly or use session
  pooling. See the same section.

## Errors from the history table

These are `IllegalStateException`s naming the history table and, where there is one, the `installed_rank`:

- `has rows but no layout marker; it is not a history table of exposed-shift`: the table name is already used by
  another table.
- `has layout ..., this exposed-shift supports up to ...`: the history was written by a newer exposed-shift; upgrade.
- `the layout marker is missing` or `is corrupt`, `the checksum is invalid`, and similar: the stored rows were edited or
  damaged. Rows are not trusted when they are read. See [History table](configuration.md#history-table).

## `no such table: schema_history` on SQLite

A plain `jdbc:sqlite::memory:` URL gives every connection its own empty database. Use a single-connection pool or a
named shared-cache database. See [SQLite](supported-versions.md#sqlite).

## `SQLITE_CANTOPEN` when two runners start together

sqlite-jdbc up to 3.49.1.0 has a defect that lets two connections opening the same new file at once fail. Use
3.50.1.0 or newer. See [SQLite](supported-versions.md#sqlite).

## H2 older than 2.2.220

Older H2 versions parse `FOR UPDATE NOWAIT` and ignore it, so the migration lock does not exclude other runners.
Upgrade H2. See [H2](locking-and-dirty-state.md#h2).

## `?` in descriptions on MySQL or MariaDB

A history table created by an earlier version keeps the character set of its database, for example `latin1`. Under a
non-strict `sql_mode` characters outside it are stored as `?`, and the next run is refused because the description
changed. Convert the table to `utf8mb4`: see
[Character set on MySQL and MariaDB](configuration.md#character-set-on-mysql-and-mariadb).

## Several runners at once

Runners on the same history table exclude each other. Runners with different history tables on one `Database` run
independently on PostgreSQL, MySQL, MariaDB and H2 and take turns on SQLite. A run whose Kotlin migrations call Exposed
schema APIs (`SchemaUtils`, `Table.exists`) must not overlap with any other run on the same `Database`; on H2, MySQL
and MariaDB the failed run leaves a failed history row that needs `repair()`. See [Threads and connections](locking-and-dirty-state.md#threads-and-connections).

[Documentation index](README.md)
