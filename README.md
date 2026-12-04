# exposed-shift

[![CI](https://github.com/MrLarkyy/exposed-shift/actions/workflows/ci.yml/badge.svg)](https://github.com/MrLarkyy/exposed-shift/actions/workflows/ci.yml)

Versioned schema migrations for [JetBrains Exposed](https://github.com/JetBrains/Exposed) 1.x.

> **Status: pre-release, under development.** Nothing is published yet. Migrations can be defined, loaded and
> applied to a database (`Shift.configure(...).migrate()`), with checksum verification, downgrade refusal,
> baselining, a dirty state for migrations that failed half-way with `repair` to clear it, a migration lock against
> concurrent runners and a schema drift check in the `testing` module. The migration scenarios run on PostgreSQL,
> MySQL and MariaDB in the integration tests (in containers, at the oldest and the newest supported version of each)
> and on SQLite and H2 in the unit tests. R2DBC is not available yet.
> See [Limitations](#limitations).

## Features

- Ordered, versioned migrations with a deterministic order
- Checksums of applied migrations, verified on every run
- Refusal to run against a database that is newer than the application (downgrade)
- Baselining of existing databases
- A `schema_history` table recording what was applied
- One migration lock per run, with a timeout, on PostgreSQL, MySQL, MariaDB, SQLite and H2 (not on in-memory SQLite)
- Dirty state: a migration that failed half-way is blocked and reported, never retried blindly, and cleared with `repair`
- A drift test that compares the migrated schema with the Exposed table definitions, in the `testing` module

See [Loading migrations](#loading-migrations) for how to define migrations and
[Running migrations](#running-migrations) for how to apply them.

## Quick start

Nothing is published yet, so build the modules from source (see [Building](#building)). Once published, add
the artifacts under the group `io.github.mrlarkyy`:

| Artifact                | Use it for                      |
|-------------------------|---------------------------------|
| `exposed-shift-exposed` | The runner and history table    |
| `exposed-shift-testing` | The drift test, in test code    |
| `exposed-shift-core`    | The model, pulled in by the others |

Put SQL files such as `V1__create_users.sql` in `src/main/resources/db/migration` (see
[Loading migrations](#loading-migrations) for the naming). Add the JDBC driver of your database as well (the
example uses H2). Then run the migrations at startup:

```kotlin
val database = Database.connect("jdbc:h2:mem:app;DB_CLOSE_DELAY=-1")
val registry = MigrationRegistry.build { sql("db/migration") }
val result = Shift.configure(database, registry).migrate()
println("Applied ${result.applied.size} migrations")
```

The imports are `org.jetbrains.exposed.v1.jdbc.Database`, `io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry`
and `io.github.mrlarkyy.exposedshift.exposed.runner.Shift`.

## Versions and checksums

Migration versions are dot-separated numbers such as `1`, `1.2` or `2024.10.01`. They are compared
numerically, segment by segment, so `1.9` comes before `1.10`. A missing segment counts as zero, so `1`,
`1.0` and `1.0.0` are the same version, as are `2024.10.01` and `2024.10.1`, and two migrations whose
versions are equal are rejected as duplicates. Gaps between versions are allowed.

The checksum of a migration is part of the compatibility contract and is written as `v1:` followed by
64 lowercase hex digits. Algorithm v1 is SHA-256 over the UTF-8 text of the migration after:

- removing a leading byte order mark,
- converting `\r\n` and a lone `\r` to `\n`,
- removing trailing spaces and tabs from every line,
- removing line breaks at the end of the text.

Nothing else is normalised, so the value is the same on every platform. A different algorithm would use a
new prefix and never change `v1` values.

## Loading migrations

Migrations come from an explicit registry. Nothing is found by scanning the classpath or by reflection: only the
SQL location and the Kotlin migrations named in the `build` block exist.

```kotlin
val registry =
    MigrationRegistry.build {
        sql("db/migration")
        kotlin("2", "create items") { SchemaUtils.create(Items) }
    }
```

`registry.migrationSet` is the ordered `MigrationSet` with a checksum for each migration. Versions must be unique
across both sources (`1` and `1.0` are the same version), otherwise `build` fails naming both origins. Calling
the builder after `build` has returned throws `IllegalStateException`.

**SQL files.** `sql(location)` reads the files directly inside one classpath directory (`db/migration` or
`db/migration/`; no `classpath:` prefix, no `..`, no leading `/`). Subdirectories and files that do not end in
`.sql` are ignored, but every file of the directory, of any name, counts against the file limit.
Every file ending in `.sql`, in any letter case, must match `V<version>__<description>.sql`: an uppercase `V`, a version such as `2024.10.01`, two underscores, and a
description in which each `_` becomes a space (`V2__add_users.sql` is "add users"). The text is read as strict
UTF-8, a leading byte order mark is removed, and the checksum is the v1 checksum of the text. A file that is
empty, badly named, not valid UTF-8 or over a limit fails with an error naming the file, as does a location
without any migration. The name pattern is a stable contract.

| Limit               | Default |
|---------------------|---------|
| size of one file    | 1 MiB   |
| files in a location | 10,000  |
| file name length    | 255     |
| total size of files | 64 MiB  |

Pass `SqlResourceLimits(...)` to `sql(location, limits)` to change them. Only `file:` and `jar:` classpath
entries are supported; a jar must contain an entry for the directory itself, which Gradle and Maven jars do. The
application's own classes in a Spring Boot executable jar are read in both URL forms Spring Boot uses
(`jar:file:app.jar!/BOOT-INF/classes!/db/migration` and, from Spring Boot 3.2, `jar:nested:/app.jar/!BOOT-INF/classes/!/db/migration`),
with the same limits; the jar needs a directory entry for `BOOT-INF/classes/`, and nothing is extracted. This is
tested with generated jars and a fake class loader that returns such URLs, not with a real Spring Boot launcher.
A location that a jar in `BOOT-INF/lib/*.jar` also has makes the whole load fail with an error naming the location,
because skipping the dependency's migrations silently would be worse: keep the migrations in the application's
own resources, in a directory name that no dependency uses.

**Kotlin migrations.** `kotlin(version, description) { ... }` takes a body that runs in a transaction, where
`SchemaUtils` or raw SQL can be used. The code of a body cannot be read, so its checksum is
`MigrationChecksum.ofText("kotlin\n<version>\n<description>")` with the version as written. This identity text is
a stable contract. A change to the body of an applied migration is not detected: change the description or add a
new version instead.

## Running migrations

`database` is an Exposed `Database`. `migrate()` creates the history table if needed, checks the history against the
registry and applies every pending migration in version order.

```kotlin
val registry = MigrationRegistry.build { sql("db/migration") }
val result = Shift.configure(database, registry).migrate()
println("Applied ${result.applied.size} migrations")
```

Each migration runs in its own transaction. On PostgreSQL and SQLite its history row is written in that transaction; on H2,
MySQL and MariaDB, which commit DDL at once, the row is written first and set to successful afterwards (see
[Failure behaviour](#failure-behaviour)). Call `migrate()` outside a transaction:
inside one it throws `IllegalStateException`. `Shift.configure(database, registry) { ... }` also accepts
`historyTable` (default `schema_history`), `appliedBy` (default `exposed-shift`), `lockTimeout` (a `java.time.Duration`) and
`baseline(...)`; invalid
values throw `IllegalArgumentException` from `configure`, before anything touches the database.

`migrate()` returns a `ShiftResult`:

| Property               | Meaning                                                                        |
|------------------------|--------------------------------------------------------------------------------|
| `applied`              | Migrations this run applied, in order                                          |
| `skipped`              | Registered migrations an earlier run already applied                           |
| `ignoredBelowBaseline` | Registered migrations at or below the baseline; neither run nor verified       |
| `baseline`             | The baseline in effect, or `null`                                              |
| `baselineRecorded`     | Whether this run wrote the baseline row                                        |
| `duration`             | How long the run took                                                          |

## Baselining an existing database

A database that already has a schema but no history table can start at a baseline: the first run records one row
of kind `BASELINE` and ignores every migration up to and including that version.

```kotlin
val registry =
    MigrationRegistry.build {
        sql("db/migration")
        kotlin("2", "create items") { SchemaUtils.create(Items) }
    }
val shift = Shift.configure(database, registry) { baseline("1", "schema created by hand") }
val result = shift.migrate()
```

Here version 1 is ignored and only version 2 is applied. The description defaults to `baseline`. The baseline
is refused if the history already holds migration rows, or a baseline row of another version. A baseline row that
is already in the history is honoured even if the configuration no longer names it. Migrations at or below the
baseline are not verified on later runs and are reported in `ignoredBelowBaseline`.

## Checking for schema drift

The `testing` module checks that the migrations build the schema your Exposed tables describe. `SchemaDrift.check`
migrates an empty database with the real runner and compares the result with the tables you pass:

```kotlin
val registry = MigrationRegistry.build { sql("db/migration") }
SchemaDrift.check(database, registry, listOf(Users, Items)).assertNoDrift()
```

The report lists missing and unexpected tables and columns, and the statements Exposed would still need to make the
database match. `assertNoDrift()` throws a plain `AssertionError` with that report, so any test framework shows it
as a failed test. The history table (`schema_history`, or the `historyTable` you set) is never reported. Pass a
block to ignore more: `ignoreTables("audit_log")`, `ignoreColumns("items.legacy_note")` (written `table.column`)
and `historyTable = "..."`. Table and column names match case-insensitively and without a schema; `historyTable`
follows the rule of `Shift.configure` (lower case `[a-z_][a-z0-9_]*`, at most 48 characters). An invalid value, or
a name with a schema such as `public.items`, throws `IllegalArgumentException`. Ignoring a column also leaves out
the statements that add, change or drop it and the indexes on it; foreign keys that reference it are still
reported. On H2 the index it creates for each foreign key is not reported as an index to drop. Known limit: on H2
a column that is a keyword such as `name` is created in upper case, but Exposed writes it quoted in lower case, so
the statements show a false `ALTER COLUMN "name" ...`; the column lists are right, and `ignoreColumns("notes.name")`
hides it.

`check` refuses a database that already has tables other than the history table and the ignored ones, so use a new
in-memory or container database for each call. `SchemaDrift.compare(database, tables)` only compares a database
that is already migrated and does not change it.

`check` and `compare` both work on SQLite. On PostgreSQL, MySQL and MariaDB, at the oldest and the newest version of
the [Supported versions](#supported-versions) table, a migrated database that matches the tables is reported clean,
and a missing table, column, unique index or foreign key is reported. A column whose default value differs from the
table (`qty INT DEFAULT 1` in the migration, `.default(0)` in the table) is reported, with the column in the
statements, on H2, PostgreSQL, MySQL and MariaDB. On SQLite it is not detected: `compare` reports the schema as clean.
On H2 the lock table of the migration lock (`<history table>_lock`, see
[Locking](#locking)) is ignored like the history table when it is found only in the database; a table of yours with
that name is still compared. The `testing` module depends on `exposed-migration-jdbc` at the lowest supported Exposed version; with a newer
Exposed, use the same version of `exposed-migration-jdbc` as of your other Exposed artifacts.

## Validation rules

Before anything is applied, `migrate()` checks the history. A violation throws `MigrationValidationException`
naming the version and nothing is changed. A row with `success = false` blocks the run, whatever its version, until
it is repaired (see [Recovering from a failed migration](#recovering-from-a-failed-migration)).

- An applied migration must have the same checksum, kind and description (compared after Unicode NFC
  normalisation) as its registered counterpart.
- An applied version that the registry does not know fails: as a downgrade (the database is newer than the
  application) if it is above the highest registered version, otherwise as a missing migration.
- A pending migration whose version is lower than the highest applied version fails as out of order.
- A baseline row must be the first migration row and there can be only one; otherwise the history is corrupt.
  A baseline row whose checksum does not match its version and description is refused as corrupt history.

Messages quote text from the history and from migration files escaped and shortened, and never contain the
JDBC URL.

## Failure behaviour

A migration that throws stops the run with `MigrationFailedException`, naming the version, description, kind,
dialect and run time. The body is run exactly once: there is no automatic retry.

| Database           | Failed migration                                                                           | History row                |
|--------------------|--------------------------------------------------------------------------------------------|----------------------------|
| PostgreSQL, SQLite | Changes are rolled back, schema changes included (tested on PostgreSQL and SQLite)         | None; the next run retries |
| H2, MySQL, MariaDB | DDL commits at once, so changes made before the failure, data included, may stay in place  | `success = false`; blocks the next run |

On H2, MySQL and MariaDB the row is written before the body runs and set to successful afterwards, so a crash
leaves it failed too. `migrate()` is refused while a failed row exists, with `MigrationValidationException`. The exception message says which case applies. Any error thrown by the migration, including
an `Error` such as `NotImplementedError`, is reported this way; only a `VirtualMachineError` such as
`OutOfMemoryError` is rethrown untouched, and it leaves the failed row in place.

SQL files with several statements run as one JDBC statement. MySQL and MariaDB accept that only with
`allowMultiQueries=true` in the JDBC URL; without it the migration fails with `MigrationFailedException`, nothing
of the file runs, and the failed row stays until `repair`. On SQLite a file with several statements runs completely in the
migration's transaction, so a failing statement rolls back the whole file.

### Recovering from a failed migration

A failed row is never retried blindly. The next `migrate()` refuses to run and throws
`MigrationValidationException` naming the version, its description, its rank and when it started, because the
migration may be partly applied. Look at the database, undo by hand what the migration did, then remove the failed
row and run again:

```kotlin
val shift = Shift.configure(database, registry)
shift.repair("2")
val result = shift.migrate()
```

`repair(version)` removes only the failed rows of that version, never a successful row or a baseline row, and
throws `IllegalArgumentException` if the version is invalid or has no failed row. It takes the migration lock, like
`migrate()`, and must be called outside a transaction. The migration then runs again with the rank it had. Nothing
repairs automatically.

`repair` never creates the history table: on a database without one it throws `IllegalArgumentException`.

## Locking

A `migrate()` that finds nothing to apply reads the history once without the lock and takes none, so it does not wait
for a run in progress and does not fail with `MigrationLockException` while another run holds the lock. On PostgreSQL
and H2 that read uses the history table of the connection's current schema; with no usable current schema, or on a
`Database` configured with a `defaultSchema`, a run always takes the lock. A current schema is not usable when it is
missing, quoted, mixed-case or otherwise not a plain identifier in the case the database folds to (lower case on
PostgreSQL, upper case on H2, so an H2 database created with `DATABASE_TO_LOWER` always locks). Otherwise
`migrate()`, and every `repair()`, holds one migration lock for its whole run, from before it reads the history, and
reads the history again under the lock.
`lockTimeout` (a `java.time.Duration`, default five minutes, above zero and at most 24 hours) sets how long a run
waits; then it throws `MigrationLockException` and changes nothing. An interrupt while waiting fails the run the
same way and keeps the thread's interrupt flag. The lock depends on the database:

| Database          | Lock                                                                                                  |
|-------------------|-------------------------------------------------------------------------------------------------------|
| PostgreSQL        | Session-level advisory lock, polled with `pg_try_advisory_lock`                                        |
| MySQL and MariaDB | Named lock, polled with `GET_LOCK(name, 0)`                                                            |
| H2                | Row lock on the table `<history table>_lock`, polled with `SELECT ... FOR UPDATE NOWAIT`              |
| SQLite            | Exclusive write transaction on the file `<database file>-shift.lock`                                  |

The key (PostgreSQL) or name (MySQL, MariaDB) comes from the current schema or database and the history table name,
so runners on the same history table exclude each other and runners on other history tables do not wait. The
derivation is fixed and will not change between versions, because an old and a new runner must agree on it. The
PostgreSQL key is the first eight bytes of SHA-256 over a versioned salt, the schema and the table. The MySQL and
MariaDB name is `exposed_shift.<database>.<table>` when that is made of ASCII letters, digits, `_` and `$` and fits the
server limit of 64 characters, and otherwise `exposed_shift#` and 32 hex digits of a SHA-256 hash.

The H2 lock table is created by `migrate()` and `repair()` on first use and kept; a crashed runner frees the lock with
its session. It needs H2 2.2.220 or newer: older versions parse `FOR UPDATE NOWAIT` and ignore it. A named in-memory
database (`jdbc:h2:mem:name;DB_CLOSE_DELAY=-1`) is locked like a file database; an unnamed `jdbc:h2:mem:` database is
private to one connection and cannot be shared between runners.

The SQLite lock is held on a small database of its own, the file `<database file>-shift.lock`, on a separate
connection. It works between processes and between connections of one process, and the operating system frees it when
a process dies. The file stays after the run and is empty; delete it only while no run is going, because removing it
under a running runner lets two runners hold the lock at once. A database without a file gets no lock and no lock
file is made: a private in-memory database (`:memory:`) or a temporary database cannot be reached by another runner,
so there is nothing to exclude, while a shared-cache or named in-memory database can be reached by several runners in
one process and they are not excluded. SQLite on a network file system is unreliable for file locking, so do not rely
on the lock there.

One `Database` may be shared by threads that call `migrate()`: the migration lock serialises their runs. Where there is
no lock (a private or temporary SQLite database, a shared-cache in-memory SQLite database), do not call `migrate()`
from two threads at once: Exposed's table-name cache of a `Database` is not synchronised, and nothing excludes the
runs, so both may apply the same pending migration.

A run with nothing to apply opens one connection and no lock connection. PostgreSQL, MySQL, MariaDB and H2 open one
extra connection of their own for the lock when a run takes it and hold it until the run ends,
so the connection pool must allow at least two connections; with a pool of size one the run fails with a pool
timeout. The SQLite lock does not take a connection from the pool. The run checks that
it still holds the lock before it records the baseline, before it starts each migration and before `repair` removes
rows. If the lock was lost, for example because the connection was dropped, the run stops with
`MigrationLockException` at the next of these checks and the migrations applied before stay applied. A lock lost
while a migration is running is noticed only after that migration has finished. PgBouncer in transaction or statement pooling mode
does not keep a session between statements and is not supported; connect the runner directly or use session pooling.

## History table

Applied migrations are recorded in a table, `schema_history` by default. Its layout is a public contract:
the column names and types below never change within layout 1, and a change needs a new layout number.

| Column              | Type            | Meaning                                                              |
|---------------------|-----------------|----------------------------------------------------------------------|
| `installed_rank`    | `INT`, primary key | Position in the history, starting at 1; row 0 is the layout marker |
| `version`           | `VARCHAR(64)`   | Migration version                                                    |
| `description`       | `VARCHAR(200)`  | Migration description                                                |
| `kind`              | `VARCHAR(16)`   | `SQL`, `KOTLIN` or `BASELINE`; `LAYOUT` is reserved for the marker row |
| `checksum`          | `VARCHAR(67)`   | Checksum, `v1:` followed by 64 hex digits                            |
| `applied_by`        | `VARCHAR(100)`  | Who applied the migration                                            |
| `applied_at`        | `BIGINT`        | Time of application, epoch milliseconds in UTC                       |
| `execution_time_ms` | `BIGINT`        | Run time in milliseconds                                             |
| `success`           | `BOOLEAN`       | False for a migration that was started and did not finish; blocks every run until `repair` |

All columns are `NOT NULL`. The table is created if it is missing, also when two processes start at once. The
first row, `installed_rank` 0 with kind `LAYOUT`, is the marker: its `version` is the layout number, currently
`1`. A table with a newer layout is refused with a message to upgrade exposed-shift, and so is a table that has
rows but no marker.

The table name has 1 to 48 characters from `a-z`, `0-9` and `_`, and does not start with a digit. The name is
quoted by the database dialect, so SQL keywords work. Schema-qualified names are not supported.

On MySQL and MariaDB a new history table is created with `CHARACTER SET utf8mb4 COLLATE utf8mb4_bin`, whatever the
default of the database. A table created by an earlier version keeps its character set and is never altered.
Converting it is your decision: run `ALTER TABLE schema_history CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_bin`
while no runner is active. Column names, types and the layout number do not change.

Rows are not trusted when they are read: an unknown kind, a non-positive rank, text longer than its column,
an invalid checksum, a negative time, a NULL or non-numeric value in any column (the marker row included), or two
successful rows with an equal version fail with a message naming the table and the `installed_rank`; raw
stored text is never echoed, only a parsed version or layout number. A NULL or non-numeric `installed_rank` itself
fails naming the table only. A table with more than 100,000 rows and a table with a newer layout fail naming the
table only, without an `installed_rank`.
Names of migration kinds have at most 16 characters, the width of the `kind` column.

A `BASELINE` row stores the baseline version and description, and its checksum is
`MigrationChecksum.ofText("baseline\n<version>\n<description>")` with the version as written. This identity text
is a stable contract. An older exposed-shift that reads a history with a `BASELINE` row fails with a message that
the kind is unknown.

## Modules

| Module    | Artifact                  | Purpose                                              |
|-----------|---------------------------|------------------------------------------------------|
| `core`    | `exposed-shift-core`      | Exposed-independent model and rules                  |
| `exposed` | `exposed-shift-exposed`   | Runner and history table on top of Exposed (JDBC)    |
| `testing` | `exposed-shift-testing`   | Test helpers, including the drift test               |

## Supported versions

| Exposed | Status                |
|---------|-----------------------|
| 1.0.0   | lowest supported      |
| 1.6.1   | current, newest verified |

| Platform | Requirement |
|----------|-------------|
| Kotlin   | 2.3 or newer |
| JVM      | 17 or newer  |

| Database   | Oldest tested | Newest tested |
|------------|---------------|---------------|
| PostgreSQL | 15            | 19            |
| MySQL      | 8.4           | 9.7           |
| MariaDB    | 10.11         | 12.3          |
| H2         | 2.2.220       | 2.5.252       |
| SQLite     | 3.50.1.0      | 3.54.1.0      |

Both ends of each database range are tested; versions in between are expected to work. Older and newer versions
are not tested. The server databases are tested against both ends on every Exposed version above.

The code compiles against the lowest supported Exposed version, and the test suite also runs against
the current and the newest verified version. CI runs the tests on JVM 17 and 21. A scheduled workflow also runs the
test suite against the newest Exposed 1.x release every week; CONTRIBUTING describes how a new version enters the
catalog and this table.

SQLite versions are versions of the sqlite-jdbc driver. The unit tests run against the newest versions and, in a
separate lane, against the oldest ones. 3.50.1.0 is the lowest sqlite-jdbc version tested: up to 3.49.1.0 a driver
defect lets two connections that open the same new database file at once fail with `SQLITE_CANTOPEN`, for example two
runners creating the lock file together.

## Databases

PostgreSQL, MySQL, MariaDB, H2 and SQLite are supported in the versions of the table under
[Supported versions](#supported-versions). The runner scenarios (ordering,
checksums, downgrade, baseline, concurrent runners, failed migrations, `repair`) and the migration lock run against
the oldest and the newest of each; H2 and SQLite run in process in the unit tests. `SchemaDrift.compare`
and `check` in the `testing` module are tested on H2 and SQLite in process and on the oldest and the newest
PostgreSQL, MySQL and MariaDB of the table.

Integration tests run SQLite and H2 in process and the other databases in Docker containers; without
Docker those tests are skipped locally and fail in CI.

### SQLite and H2

The same migration scenarios (apply, second run, baseline, failed migration, `repair`, validation) run on a SQLite
file database, a shared-cache in-memory SQLite database, an H2 in-memory database and an H2 file database. The
scenario with concurrent runners is skipped on in-memory SQLite, which has no migration lock.

In-memory SQLite: with a plain `jdbc:sqlite::memory:` URL every connection gets its own empty database, so
the history table created by one connection is missing on the next (`no such table: schema_history`), and
`Database.connect(url)` on that URL fails the run. Use a connection pool that keeps exactly one connection, or a
named shared-cache database such as `jdbc:sqlite:file:app?mode=memory&cache=shared` and keep one connection open for as long as
the database is needed, because the database is dropped when its last connection closes. An in-memory SQLite
database has no migration lock.

SQLite DDL limits that matter in a migration:

- `ALTER TABLE` can rename a table or column and add or drop a column. An added column cannot be a `PRIMARY KEY` or
  `UNIQUE`, and a `NOT NULL` column needs a non-`NULL` default. To change anything else, rebuild the table in one
  migration: create the new table, copy the rows, drop the old table and rename the new one. The migration runs in
  one transaction, so a failure leaves the old table. `DROP COLUMN` is refused for a `PRIMARY KEY` or `UNIQUE`
  column, an indexed column, a column in a foreign key or a `CHECK` constraint, a generated column, and a column that
  a view or trigger uses; rebuild the table for those too.
- `PRAGMA foreign_keys = OFF` has no effect inside a migration, because it runs in a transaction: where the
  connection has enabled foreign keys they stay enforced, and a migration that relies on turning them off fails.
  SQLite enforces foreign keys only on a connection that enabled them (the default is off), so set
  `PRAGMA foreign_keys = ON` in the connection setup if you want them checked.
- `VACUUM` cannot run inside a transaction, so a migration containing it fails and leaves no history row. Run it
  outside the migrations.

## Performance

Building the registry reads and hashes every SQL file once, which is the largest start-up cost. A run with nothing
pending then takes no lock, reads the history table in one short transaction and compares the checksums of the
applied migrations. exposed-shift scans no classpath for migrations and uses no reflection: SQL files are read
from the locations you name, and Kotlin migrations are registered explicitly. The time budgets and measured
numbers are in [docs/performance.md](docs/performance.md); they depend on the machine and are not a
guarantee.

## Limitations

- JDBC only; R2DBC is not available yet.
- Several `Shift` instances with different history tables on one `Database` take different locks, so they must not
  run at the same time: serialise them in your code. They share Exposed's table-name cache of that `Database`, which
  is not synchronised.
- The SQLite lock excludes nothing on an in-memory or temporary database, and does not work reliably on network
  file systems. The H2 lock needs H2 2.2.220 or newer and a connection pool of at least two connections, and does
  not work on an unnamed `jdbc:h2:mem:` database (see [Locking](#locking)).
- SQLite has limited `ALTER TABLE`, ignores `PRAGMA foreign_keys` and rejects `VACUUM` inside a migration, and plain
  in-memory SQLite needs a single connection or a shared cache (see [SQLite and H2](#sqlite-and-h2)).
- H2, MySQL and MariaDB commit DDL at once, so a migration that failed half way may be partly applied: DDL and
  statements before the failing one stay, and the row stays failed until you check the database and call `repair`.
- PostgreSQL runs every migration in a transaction, so a statement that cannot run inside a transaction block, such
  as `CREATE INDEX CONCURRENTLY` or `VACUUM`, fails the migration with `MigrationFailedException`. Nothing is
  recorded and nothing is created; run such statements outside exposed-shift.
- On MySQL and MariaDB a file with several statements needs `allowMultiQueries=true` in the JDBC URL (see
  [Failure behaviour](#failure-behaviour)).
- On MySQL and MariaDB a history table created by an earlier version uses the character set of the database it was
  created in. If that is a character set such as `latin1`, a description with characters outside it fails the
  migration with `MigrationFailedException` before the migration runs, but only under a strict `sql_mode`. Without it
  MySQL stores `?` for such characters, and the next run is refused as a renamed description. MariaDB 10.11 creates
  databases in `latin1` by default. The same holds for a configured `appliedBy`: written to such a table it fails
  the run under a strict `sql_mode` and is stored with `?` otherwise (later runs never compare `appliedBy`). Convert
  such a table as described under [History table](#history-table).
- The drift check does not detect a changed column default on SQLite (see
  [Checking for schema drift](#checking-for-schema-drift)).
- Only PostgreSQL, MySQL, MariaDB, H2 and SQLite are tested; the table under
  [Supported versions](#supported-versions) lists their versions.
- Only `file:` and `jar:` classpath entries are tested for SQL files; a jar needs directory entries. SQL files in a
  jar inside another jar (`BOOT-INF/lib/*.jar`) cannot be read, and such a location fails the whole load; keep
  them in the application's own resources, in a directory name that no dependency uses. Spring Boot is tested with
  generated jars, not with a real launcher.
- Schema-qualified history table names are not supported.

## Building

```bash
./gradlew build
./gradlew test testCurrent testNewest
./gradlew integrationTest   # needs Docker for PostgreSQL, MySQL and MariaDB
```

To use a build in another project, run `./gradlew publishToMavenLocal` and add `mavenLocal()` to the
`repositories` of the consuming project. The artifacts are installed in the local Maven repository under the group
`io.github.mrlarkyy` with the version from `gradle.properties`.

See [CONTRIBUTING.md](CONTRIBUTING.md) for details.

## License

Apache License 2.0, see [LICENSE](LICENSE).
