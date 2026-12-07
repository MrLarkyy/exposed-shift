# Configuration

This page lists the options of `Shift.configure` and describes the history table in which applied migrations are
recorded.

## Options

`Shift.configure(database, registry) { ... }` accepts these options:

| Option         | Default          | Meaning                                                                         |
|----------------|------------------|---------------------------------------------------------------------------------|
| `historyTable` | `schema_history` | Name of the history table, `table` or `schema.table`; see [History table](#history-table) |
| `appliedBy`    | `exposed-shift`  | Text stored as `applied_by` in the rows this runner writes                      |
| `lockTimeout`  | five minutes     | A `java.time.Duration`, above zero and at most 24 hours; see [Locking](locking-and-dirty-state.md#locking) |
| `baseline(...)`| none             | Starts a database without a history at a version; see [Baseline](baseline.md)   |
| `sqliteLockConnection` | none     | Opens the SQLite lock file when `DriverManager` cannot; see [SQLite](locking-and-dirty-state.md#sqlite) |

```kotlin
val registry = MigrationRegistry.build { sql("db/migration") }
val shift =
    Shift.configure(database, registry) {
        historyTable = "my_schema_history"
        appliedBy = "deploy"
        lockTimeout = Duration.ofSeconds(30)
    }
val result = shift.migrate()
```

`appliedBy` is not blank, has at most 100 characters and holds no control or invisible characters. Invalid values throw
`IllegalArgumentException` from `configure`, before anything touches the database.

## History table

Applied migrations are recorded in a table, `schema_history` by default. Its layout is a public contract: the column
names and types below never change within layout 1, and a change needs a new layout number.

| Column              | Type               | Meaning                                                                                    |
|---------------------|--------------------|--------------------------------------------------------------------------------------------|
| `installed_rank`    | `INT`, primary key | Position in the history, starting at 1; row 0 is the layout marker                         |
| `version`           | `VARCHAR(64)`      | Migration version                                                                          |
| `description`       | `VARCHAR(200)`     | Migration description                                                                      |
| `kind`              | `VARCHAR(16)`      | `SQL`, `KOTLIN` or `BASELINE`; `LAYOUT` is reserved for the marker row                     |
| `checksum`          | `VARCHAR(67)`      | Checksum, `v1:` followed by 64 hex digits                                                  |
| `applied_by`        | `VARCHAR(100)`     | Who applied the migration                                                                  |
| `applied_at`        | `BIGINT`           | Time of application, epoch milliseconds in UTC                                             |
| `execution_time_ms` | `BIGINT`           | Run time in milliseconds                                                                   |
| `success`           | `BOOLEAN`          | False for a migration that was started and did not finish; blocks every run until `repair` |

All columns are `NOT NULL`. The table is created if it is missing, also when two processes start at once. The first
row, `installed_rank` 0 with kind `LAYOUT`, is the marker: its `version` is the layout number, currently `1`. A table
with a newer layout is refused with a message to upgrade exposed-shift, and so is a table that has rows but no
marker.

The marker row is not a migration, so do not count the rows of the table with your own SQL. `Shift.history()`
returns the rows without the marker, in rank order (a baseline row is part of the result, with kind `BASELINE`); it
takes no migration lock and creates nothing, and returns an empty list while the table does not exist.
`Shift.failedVersions()` returns the versions of the failed rows. Both throw `IllegalStateException` for a table that
cannot be read, with the messages `migrate()` gives.

```kotlin
val shift = Shift.configure(database, registry)
val applied = shift.history().filter { it.success && it.migration.kind != MigrationKind.BASELINE }
```

The table name has 1 to 48 characters from `a-z`, `0-9` and `_`, and does not start with a digit. The name is quoted
by the database dialect, so SQL keywords work.

The name may be qualified as `schema.table` to keep the history in another schema. The schema part follows the same
rule as the table part, with 1 to 63 characters. On PostgreSQL and H2 it is a schema; on MySQL and MariaDB it is a
database. The schema must already exist: it is never created, and a missing schema fails with a message naming the
history table and the schema. SQLite does not support a schema-qualified history table: `migrate` and `repair`
fail with an `IllegalStateException` naming SQLite before anything is created. Only the history table and its lock live in that schema; migrations still
run in the schema of the connection. A qualifier that names the connection's current schema or database uses the same
table and the same lock as the unqualified name. The one exception is H2 with a table part that is an SQL keyword
(for example `order`): H2 would address another table with the qualifier than without, so `migrate` and `repair` refuse
the qualified name with an `IllegalStateException` instead of splitting the history. An invalid name is rejected with an `IllegalArgumentException`
before any SQL runs; the message names the problem, not the value. For example, `historyTable = "audit.schema_history"`
keeps the history in the schema `audit`.

Rows are not trusted when they are read: an unknown kind, a non-positive rank, text longer than its column, an invalid
checksum, a negative time, a NULL or non-numeric value in any column (the marker row included), or two successful rows
with an equal version fail with a message naming the table and the `installed_rank`; raw stored text is never echoed,
only a parsed version or layout number. A NULL or non-numeric `installed_rank` itself fails naming the table only. A
table with more than 100,000 rows and a table with a newer layout fail naming the table only, without an
`installed_rank`. Names of migration kinds have at most 16 characters, the width of the `kind` column.

A `BASELINE` row stores the baseline version and description, and its checksum is
`MigrationChecksum.ofText("baseline\n<version>\n<description>")` with the version as written. This identity text is a
stable contract. An older exposed-shift that reads a history with a `BASELINE` row fails with a message that the kind
is unknown.

### Character set on MySQL and MariaDB

On MySQL and MariaDB a new history table is created with `CHARACTER SET utf8mb4 COLLATE utf8mb4_bin`, whatever the
default of the database. A table created by an earlier version keeps its character set and is never altered.
Converting it is your decision: run `ALTER TABLE schema_history CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_bin`
while no runner is active. Column names, types and the layout number do not change.

A history table created by an earlier version uses the character set of the database it was created in. If that is a
character set such as `latin1`, a description with characters outside it fails the migration with
`MigrationFailedException` before the migration runs, but only under a strict `sql_mode`. Without it MySQL stores `?`
for such characters, and the next run is refused as a renamed description. MariaDB 10.11 creates databases in
`latin1` by default. The same holds for a configured `appliedBy`: written to such a table it fails the run under a
strict `sql_mode` and is stored with `?` otherwise (later runs never compare `appliedBy`). Convert such a table as
described above.

[Documentation index](README.md)
