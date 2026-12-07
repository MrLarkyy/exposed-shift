# Drift testing

The `testing` module (`exposed-shift-testing`) checks that the migrations build the schema your Exposed tables
describe. `SchemaDrift.check` migrates an empty database with the real runner and compares the result with the tables
you pass:

```kotlin
val registry = MigrationRegistry.build { sql("db/migration") }
SchemaDrift.check(database, registry, listOf(Users, Items)).assertNoDrift()
```

The report lists missing and unexpected tables and columns, and the statements Exposed would still need to make the
database match. `assertNoDrift()` throws a plain `AssertionError` with that report, so any test framework shows it as
a failed test. The history table (`schema_history`, or the `historyTable` you set) is never reported. Pass a block to
ignore more: `ignoreTables("audit_log")`, `ignoreColumns("items.legacy_note")` (written `table.column`) and
`historyTable = "..."`. Table and column names match case-insensitively and without a schema; `historyTable` follows
the rule of `Shift.configure` (lower case `[a-z_][a-z0-9_]*`, at most 48 characters). An invalid value, or a name with
a schema such as `public.items`, throws `IllegalArgumentException`. Ignoring a column also leaves out the statements
that add, change or drop it and the indexes on it; foreign keys that reference it are still reported. On H2 the index
it creates for each foreign key is not reported as an index to drop. Known limit: on H2 a column that is a keyword
such as `name` is created in upper case, but Exposed writes it quoted in lower case, so the statements show a false
`ALTER COLUMN "name" ...`; the column lists are right, and `ignoreColumns("notes.name")` hides it.

`check` refuses a database that already has tables other than the history table and the ignored ones, so use a new
in-memory or container database for each call. `SchemaDrift.compare(database, tables)` only compares a database that
is already migrated and does not change it.

## What is tested

`check` and `compare` both work on SQLite. On PostgreSQL, MySQL and MariaDB, at the oldest and the newest version of
the [Supported versions](../README.md#supported-versions) table, a migrated database that matches the tables is
reported clean, and a missing table, column, unique index or foreign key is reported. A column whose default value
differs from the table (`qty INT DEFAULT 1` in the migration, `.default(0)` in the table) is reported, with the column
in the statements, on H2, PostgreSQL, MySQL and MariaDB. On SQLite it is not detected: `compare` reports the schema as
clean. On H2 the lock table of the migration lock (`<history table>_lock`, see
[Locking](locking-and-dirty-state.md#locking)) is ignored like the history table when it is found only in the
database; a table of yours with that name is still compared.

## Dependencies

The `testing` module declares `exposed-migration-jdbc` at the lowest supported Exposed version. That version is a
minimum, not a pin: Gradle resolves the highest version found in your dependency graph, so with your other Exposed
artifacts at a newer version, `exposed-migration-jdbc` follows them once you declare it yourself next to them
(`testImplementation("org.jetbrains.exposed:exposed-migration-jdbc:<your Exposed version>")`). Maven takes the declared
version as a soft requirement, so declare `exposed-migration-jdbc` with the same version as your other Exposed
artifacts there. Mixing Exposed artifacts of different versions is not supported by Exposed itself.

[Documentation index](README.md)
