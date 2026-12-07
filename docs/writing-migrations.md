# Writing migrations

This page covers how migrations are named and versioned, where they are loaded from, how they are checked before a
run, and what to watch for in the SQL of each database.

## Versions and checksums

Migration versions are dot-separated numbers such as `1`, `1.2` or `2024.10.01`. They are compared numerically,
segment by segment, so `1.9` comes before `1.10`. A missing segment counts as zero, so `1`, `1.0` and `1.0.0` are the
same version, as are `2024.10.01` and `2024.10.1`, and two migrations whose versions are equal are rejected as
duplicates. Gaps between versions are allowed.

The checksum of a migration is part of the compatibility contract and is written as `v1:` followed by 64 lowercase
hex digits. Algorithm v1 is SHA-256 over the UTF-8 text of the migration after:

- removing a leading byte order mark,
- converting `\r\n` and a lone `\r` to `\n`,
- removing trailing spaces and tabs from every line,
- removing line breaks at the end of the text.

Nothing else is normalised, so the value is the same on every platform. A different algorithm would use a new prefix
and never change `v1` values.

## Loading migrations

Migrations come from an explicit registry. Nothing is found by scanning the classpath or by reflection: only the SQL
location and the Kotlin migrations named in the `build` block exist.

```kotlin
val registry =
    MigrationRegistry.build {
        sql("db/migration")
        kotlin("2", "create items") { SchemaUtils.create(Items) }
    }
```

`registry.migrationSet` is the ordered `MigrationSet` with a checksum for each migration. Versions must be unique
across both sources (`1` and `1.0` are the same version), otherwise `build` fails naming both origins. Calling the
builder after `build` has returned throws `IllegalStateException`.

### SQL files

`sql(location)` reads the files directly inside one classpath directory (`db/migration` or `db/migration/`; no
`classpath:` prefix, no `..`, no leading `/`). Subdirectories and files that do not end in `.sql` are ignored, but
every file of the directory, of any name, counts against the file limit. Every file ending in `.sql`, in any letter
case, must match `V<version>__<description>.sql`: an uppercase `V`, a version such as `2024.10.01`, two underscores,
and a description in which each `_` becomes a space (`V2__add_users.sql` is "add users"). The text is read as strict
UTF-8, a leading byte order mark is removed, and the checksum is the v1 checksum of the text. A file that is empty,
badly named, not valid UTF-8 or over a limit fails with an error naming the file, as does a location without any
migration. The name pattern is a stable contract.

| Limit               | Default |
|---------------------|---------|
| size of one file    | 1 MiB   |
| files in a location | 10,000  |
| file name length    | 255     |
| total size of files | 64 MiB  |

Pass `SqlResourceLimits(...)` to `sql(location, limits)` to change them.

### Jars and Spring Boot

Only `file:` and `jar:` classpath entries are supported. These shapes are read:

- a plain jar (`jar:file:lib.jar!/db/migration`);
- the application's own classes in a Spring Boot executable jar, in both URL forms Spring Boot uses
  (`jar:file:app.jar!/BOOT-INF/classes!/db/migration` and, from Spring Boot 3.2,
  `jar:nested:/app.jar/!BOOT-INF/classes/!/db/migration`);
- a dependency jar in `BOOT-INF/lib` of such a jar, in both forms
  (`jar:file:app.jar!/BOOT-INF/lib/dep.jar!/db/migration` and
  `jar:nested:/app.jar/!BOOT-INF/lib/dep.jar/!/db/migration`).

The conditions are the same everywhere: the outer jar is a local file, the jar contains an entry for the directory
itself (Gradle, Maven and the Spring Boot plugins write them; a jar without directory entries is not found), nothing
is extracted, and the limits above apply. A dependency jar in `BOOT-INF/lib` is read through the jar connection that
the Spring Boot launcher returns for its URL.

When the same location exists in several roots, for example in the application's own classes and in a dependency
jar, the files of all roots are merged. A file name that appears in two roots, or two files with the same version, is
an error naming both, so a dependency's migration is never skipped silently; give the application's own migrations
versions that no dependency uses.

The `jar:nested:` form is tested with a real Spring Boot 4.0 launcher: a sample application started with `java -jar`
applies migrations from its own classes and from a dependency jar. The older
`jar:file:app.jar!/BOOT-INF/lib/dep.jar!/` form, used up to Spring Boot 3.1, is tested only with generated jars and a
fake class loader. A jar nested more than one level deep is not read and fails with an error.

### Kotlin migrations

`kotlin(version, description) { ... }` takes a body that runs in a transaction, where `SchemaUtils` or raw SQL can be
used. The code of a body cannot be read, so its checksum is `MigrationChecksum.ofText("kotlin\n<version>\n<description>")`
with the version as written. This identity text is a stable contract. A change to the body of an applied migration is
not detected: change the description or add a new version instead.

## Validation rules

Before anything is applied, `migrate()` checks the history. A violation throws `MigrationValidationException` naming
the version and nothing is changed. A row with `success = false` blocks the run, whatever its version, until it is
repaired (see [Recovering from a failed migration](locking-and-dirty-state.md#recovering-from-a-failed-migration)).

- An applied migration must have the same checksum, kind and description (compared after Unicode NFC normalisation) as
  its registered counterpart.
- An applied version that the registry does not know fails: as a downgrade (the database is newer than the
  application) if it is above the highest registered version, otherwise as a missing migration.
- A pending migration whose version is lower than the highest applied version fails as out of order.
- A baseline row must be the first migration row and there can be only one; otherwise the history is corrupt. A
  baseline row whose checksum does not match its version and description is refused as corrupt history.

Messages quote text from the history and from migration files escaped and shortened, and never contain the JDBC URL.

## SQL notes per database

### SQLite

SQLite DDL limits that matter in a migration:

- `ALTER TABLE` can rename a table or column and add or drop a column. An added column cannot be a `PRIMARY KEY` or
  `UNIQUE`, and a `NOT NULL` column needs a non-`NULL` default. To change anything else, rebuild the table in one
  migration: create the new table, copy the rows, drop the old table and rename the new one. The migration runs in one
  transaction, so a failure leaves the old table. `DROP COLUMN` is refused for a `PRIMARY KEY` or `UNIQUE` column, an
  indexed column, a column in a foreign key or a `CHECK` constraint, a generated column, and a column that a view or
  trigger uses; rebuild the table for those too.
- `PRAGMA foreign_keys = OFF` has no effect inside a migration, because it runs in a transaction: where the
  connection has enabled foreign keys they stay enforced, and a migration that relies on turning them off fails.
  SQLite enforces foreign keys only on a connection that enabled them (the default is off), so set
  `PRAGMA foreign_keys = ON` in the connection setup if you want them checked.
- `VACUUM` cannot run inside a transaction, so a migration containing it fails and leaves no history row. Run it
  outside the migrations.

A SQL file with several statements runs completely in the migration's transaction, so a failing statement rolls back
the whole file. For in-memory SQLite see [Supported versions](supported-versions.md).

### MySQL and MariaDB

SQL files with several statements run as one JDBC statement. MySQL and MariaDB accept that only with
`allowMultiQueries=true` in the JDBC URL; without it the migration fails with `MigrationFailedException`, nothing of
the file runs, and the failed row stays until `repair` (see
[Recovering from a failed migration](locking-and-dirty-state.md#recovering-from-a-failed-migration)).

### PostgreSQL

PostgreSQL runs every migration in a transaction, so a statement that cannot run inside a transaction block, such as
`CREATE INDEX CONCURRENTLY` or `VACUUM`, fails the migration with `MigrationFailedException`. Nothing is recorded and
nothing is created; run such statements outside exposed-shift.

[Documentation index](README.md)
