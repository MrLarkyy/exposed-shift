# Locking and dirty state

This page describes how exposed-shift keeps two runners apart, what happens when a migration fails half-way and how
to recover.

## Locking

`migrate()`, and every `repair()`, holds one migration lock for its whole run, from before it reads the history, and
reads the history again under the lock. `lockTimeout` (a `java.time.Duration`, default five minutes, above zero and at
most 24 hours) sets how long a run waits; then it throws `MigrationLockException` and changes nothing. An interrupt
while waiting fails the run the same way and keeps the thread's interrupt flag. The lock depends on the database:

| Database          | Lock                                                                                     |
|-------------------|------------------------------------------------------------------------------------------|
| PostgreSQL        | Session-level advisory lock, polled with `pg_try_advisory_lock`                          |
| MySQL and MariaDB | Named lock, polled with `GET_LOCK(name, 0)`                                              |
| H2                | Row lock on the table `<history table>_lock`, polled with `SELECT ... FOR UPDATE NOWAIT` |
| SQLite            | Exclusive write transaction on the file `<database file>-shift.lock`                     |

On PostgreSQL, MySQL, MariaDB and H2 the lock is keyed by the history table, so runners on the same history table
exclude each other and runners on other history tables do not wait. The PostgreSQL key and the MySQL and MariaDB name
also use the schema or database, and the H2 lock table uses the table name. The schema is the qualifier of a
schema-qualified history table (`schema.table`), otherwise the current schema or database of the connection, which is not
the schema that `defaultSchema` of the Exposed `DatabaseConfig` names; with `defaultSchema` set, runners may exclude each
other more than needed, never less. The H2 lock table is created in the schema of the history table only when the name
is qualified; without a qualifier it is created in the schema of the connection. SQLite has one lock per database
file: runs on one SQLite file take turns whatever their history table, because SQLite allows one writer per file. The
derivation is fixed and will not change between versions, because an old and a new runner must agree on it. The
PostgreSQL key is the first eight bytes of SHA-256 over a versioned salt, the schema and the table. The MySQL and
MariaDB name is `exposed_shift.<database>.<table>` when that is made of ASCII letters, digits, `_` and `$` and fits
the server limit of 64 characters, and otherwise `exposed_shift#` and 32 hex digits of a SHA-256 hash. A MySQL or
MariaDB server may compare lock names without regard to case, so databases whose names differ only in case can share a
lock; their runners then wait for each other, which is safe.

### The run with nothing to apply

A `migrate()` that finds nothing to apply reads the history once without the lock and takes none, so it does not wait
for a run in progress and does not fail with `MigrationLockException` while another run holds the lock. On PostgreSQL
and H2 that read uses the history table of the connection's current schema; with no usable current schema, or on a
`Database` configured with a `defaultSchema`, a run always takes the lock. A current schema is not usable when it is
missing, quoted, mixed-case or otherwise not a plain identifier in the case the database folds to (lower case on
PostgreSQL, upper case on H2, so an H2 database created with `DATABASE_TO_LOWER` always locks).

### H2

The H2 lock table is created by `migrate()` and `repair()` on first use and kept; a crashed runner frees the lock with
its session. It needs H2 2.2.220 or newer: older versions parse `FOR UPDATE NOWAIT` and ignore it. A named in-memory
database (`jdbc:h2:mem:name;DB_CLOSE_DELAY=-1`) is locked like a file database; an unnamed `jdbc:h2:mem:` database is
private to one connection and cannot be shared between runners.

The lock table of a history table `x` is `x_lock`. A second history table that is itself named `x_lock` (for example
`orders` and `orders_lock` in one database) can collide with that lock table. The outcome depends on the database's
identifier case and on which table exists first; no row of either table changes in any case:

- Default H2 folds the unquoted history table name to upper case (`ORDERS_LOCK`) and the lock table is created with
  its exact lower case name (`orders_lock`), so they are two tables. If the lock table exists first, creating the
  history table `orders_lock` fails every time, because Exposed finds the lock table by a case-insensitive name match.
  If the history table exists first, both work on their separate tables.
- With `DATABASE_TO_LOWER=TRUE` both names are the same table, so both orders fail: creating the history table
  after the lock table fails, and taking the lock of `orders` after the history table fails with an
  `IllegalStateException` ("The H2 migration lock could not be taken", SQLState 42S22: the history table has no
  lock column).

Avoid history table names that end in `_lock`.

### SQLite

The SQLite lock is held on a small database of its own, the file `<database file>-shift.lock`, on a separate
connection. One file serves every history table: SQLite allows one writer per database file, so runs on one SQLite file
take turns whatever their history table, and a run waits for the lock up to the lock timeout. The lock works between
processes and between connections of one process, and the operating system frees it when
a process dies. The file stays after the run and is empty; delete it only while no run is going, because removing it
under a running runner lets two runners hold the lock at once. A database without a file gets no lock and no lock file
is made: a private in-memory database (`:memory:`) or a temporary database cannot be reached by another runner, so
there is nothing to exclude, while a shared-cache or named in-memory database can be reached by several runners in one
process and they are not excluded. SQLite on a network file system is unreliable for file locking, so do not rely on
the lock there.

The lock file is opened with `DriverManager`. A host that deregisters JDBC drivers, such as a plugin container that
unloads and reloads the classes of a plugin, can leave `DriverManager` without the SQLite driver, and the run then
fails with `the SQLite lock file could not be opened`. Set `sqliteLockConnection` to open the file yourself; it gets the
JDBC URL of the lock file and returns a new connection, which the runner closes:

```kotlin
val shift =
    Shift.configure(database, registry) {
        sqliteLockConnection = { url -> org.sqlite.JDBC().connect(url, java.util.Properties()) }
    }
```

The option is ignored on every other database.

### Threads and connections

One `Database` may be shared by threads that call `migrate()`: the migration lock serialises their runs. Where there
is no lock (a private or temporary SQLite database, a shared-cache in-memory SQLite database), do not call
`migrate()` from two threads at once: Exposed's table-name cache of a `Database` is not synchronised, and nothing
excludes the runs, so both may apply the same pending migration.

The lock is taken on its own connection, not on the connection the migrations run on. That is deliberate: H2 and
SQLite locks are tied to transactions and would be lost with the transaction of a migration, and Exposed opens a new
connection for each transaction, so the connection that holds the migration lock would not be the one that applies the
migration. A lock on the run's own connection would also hide a lost lock from the runner.

A run with nothing to apply opens one connection and no lock connection. PostgreSQL, MySQL, MariaDB and H2 open one
extra connection of their own for the lock when a run takes it and hold it until the run ends, so the connection pool
needs one lock connection per running `migrate()` or `repair()` plus one connection for the run's transactions; with
too few connections the run fails with a pool timeout. The SQLite lock does
not take a connection from the pool. The run checks that it still holds the lock before it records the baseline,
before it starts each migration and before `repair` removes rows. If the lock was lost, for example because the
connection was dropped, the run stops with `MigrationLockException` at the next of these checks and the migrations
applied before stay applied. A lock lost while a migration is running is noticed only after that migration has
finished. PgBouncer in transaction or statement pooling mode does not keep a session between statements and is not
supported; connect the runner directly or use session pooling.

Several `Shift` instances with different history tables on one `Database` are supported: on PostgreSQL, MySQL, MariaDB
and H2 they take different locks and run independently, on SQLite they take turns. They share Exposed's table-name
cache of that `Database`, which is not synchronised; Shift serialises its own accesses to it per `Database` in short
sections that never include a migration. A run whose Kotlin migrations call Exposed schema APIs (`SchemaUtils`,
`Table.exists`) must not overlap with any other run on the same `Database`: the cache can then give a wrong answer or
fail with a `NullPointerException`, and on H2, MySQL and MariaDB the failed run leaves a failed history row that needs
`repair()`.

## Failure behaviour

A migration that throws stops the run with `MigrationFailedException`, naming the version, description, kind, dialect
and run time. The body is run exactly once: there is no automatic retry. The exception also has `version` and
`description`, and for a SQL file `fileName` (the file name without any directory) and `line`, the 1-based line where
the failing statement starts. On MySQL and MariaDB the statements run one by one, so the line is exact, except for a file sent as one text (it
creates a stored program). On PostgreSQL and H2 it comes from the position or the statement text that the database
reports and is `null` when that cannot be mapped to one statement. It is also `null` on SQLite and for a Kotlin
migration. Neither value is a path.

| Database           | Failed migration                                                                          | History row                            |
|--------------------|-------------------------------------------------------------------------------------------|----------------------------------------|
| PostgreSQL, SQLite | Changes are rolled back, schema changes included (tested on PostgreSQL and SQLite)        | None; the next run retries             |
| H2, MySQL, MariaDB | DDL commits at once, so changes made before the failure, data included, may stay in place | `success = false`; blocks the next run |
| Any database, a migration that opted out of the transaction | Each statement committed at once, so changes made before the failure may stay in place | `success = false`; blocks the next run |

A migration can opt out of the transaction on any database; see
[Running a migration outside a transaction](writing-migrations.md#running-a-migration-outside-a-transaction).

On H2, MySQL and MariaDB, and for every opted-out migration, the row is written before the body runs and set to successful afterwards, so a crash leaves
it failed too. `migrate()` is refused while a failed row exists, with `MigrationValidationException`. The exception
message says which case applies. Any error thrown by the migration, including an `Error` such as
`NotImplementedError`, is reported this way; only a `VirtualMachineError` such as `OutOfMemoryError` is rethrown
untouched, and it leaves the failed row in place.

On MySQL and MariaDB a SQL file with several statements runs one statement at a time, so the statements before the
failing one stay applied; see [MySQL and MariaDB](writing-migrations.md#mysql-and-mariadb).

## Recovering from a failed migration

A failed row is never retried blindly. The next `migrate()` refuses to run and throws `MigrationValidationException`
naming the version, its description, its rank and when it started, because the migration may be partly applied.
`shift.failedVersions()` lists these versions without running anything, and the `reason` of the exception is
`MigrationValidationReason.FailedMigration`. Look
at the database, undo by hand what the migration did, then remove the failed row and run again:

```kotlin
val shift = Shift.configure(database, registry)
shift.repair("2")
val result = shift.migrate()
```

`repair(version)` removes only the failed rows of that version, never a successful row or a baseline row, and throws
`IllegalArgumentException` if the version is invalid or has no failed row. It takes the migration lock, like
`migrate()`, and must be called outside a transaction. The migration then runs again with the rank it had. Nothing
repairs automatically.

`repair` never creates the history table: on a database without one it throws `IllegalArgumentException`.

[Documentation index](README.md)
