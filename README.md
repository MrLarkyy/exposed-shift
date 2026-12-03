# exposed-shift

[![CI](https://github.com/MrLarkyy/exposed-shift/actions/workflows/ci.yml/badge.svg)](https://github.com/MrLarkyy/exposed-shift/actions/workflows/ci.yml)

Versioned schema migrations for [JetBrains Exposed](https://github.com/JetBrains/Exposed) 1.x.

> **Status: pre-release, under development.** Nothing is published yet. Migrations can be defined and loaded
> (model, checksums, a registry of Kotlin and SQL migrations) and the `exposed` module has the history table,
> but migrations cannot yet be applied to a database.

## Planned features

- Ordered, versioned migrations with a deterministic order
- Checksums of applied migrations, verified on every run
- Refusal to run against a database that is newer than the application (downgrade)
- Baselining of existing databases
- A lock per database dialect so that only one runner migrates at a time
- Dirty state: a migration that failed half-way is recorded and reported, never retried blindly
- A `schema_history` table recording what was applied
- A drift test that compares the live schema with the Exposed table definitions

See [Loading migrations](#loading-migrations) for how to define migrations. Applying them to a database is not
implemented yet.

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
entries are supported; a jar must contain an entry for the directory itself, which Gradle and Maven jars do. Nested
jar URLs, such as in a Spring Boot executable jar (`jar:file:app.jar!/BOOT-INF/classes!/db/migration`), are not
supported and are rejected with an error.

**Kotlin migrations.** `kotlin(version, description) { ... }` takes a body that runs in a transaction, where
`SchemaUtils` or raw SQL can be used. The code of a body cannot be read, so its checksum is
`MigrationChecksum.ofText("kotlin\n<version>\n<description>")` with the version as written. This identity text is
a stable contract. A change to the body of an applied migration is not detected: change the description or add a
new version instead.

## History table

Applied migrations are recorded in a table, `schema_history` by default. Its layout is a public contract:
the column names and types below never change within layout 1, and a change needs a new layout number.

| Column              | Type            | Meaning                                                              |
|---------------------|-----------------|----------------------------------------------------------------------|
| `installed_rank`    | `INT`, primary key | Position in the history, starting at 1; row 0 is the layout marker |
| `version`           | `VARCHAR(64)`   | Migration version                                                    |
| `description`       | `VARCHAR(200)`  | Migration description                                                |
| `kind`              | `VARCHAR(16)`   | `SQL` or `KOTLIN`; `LAYOUT` is reserved for the marker row           |
| `checksum`          | `VARCHAR(67)`   | Checksum, `v1:` followed by 64 hex digits                            |
| `applied_by`        | `VARCHAR(100)`  | Who applied the migration                                            |
| `applied_at`        | `BIGINT`        | Time of application, epoch milliseconds in UTC                       |
| `execution_time_ms` | `BIGINT`        | Run time in milliseconds                                             |
| `success`           | `BOOLEAN`       | False for a row that records a failed migration                      |

All columns are `NOT NULL`. The table is created if it is missing, also when two processes start at once. The
first row, `installed_rank` 0 with kind `LAYOUT`, is the marker: its `version` is the layout number, currently
`1`. A table with a newer layout is refused with a message to upgrade exposed-shift, and so is a table that has
rows but no marker.

The table name has 1 to 48 characters from `a-z`, `0-9` and `_`, and does not start with a digit. The name is
quoted by the database dialect, so SQL keywords work. Schema-qualified names are not supported.

Rows are not trusted when they are read: an unknown kind, a non-positive rank, text longer than its column,
an invalid checksum, a negative time, a NULL or non-numeric value in any column (the marker row included), or two
successful rows with an equal version fail with a message naming the table and the `installed_rank`; raw
stored text is never echoed, only a parsed version or layout number. A NULL or non-numeric `installed_rank` itself
fails naming the table only. A table with more than 100,000 rows and a table with a newer layout fail naming the
table only, without an `installed_rank`.
Names of migration kinds have at most 16 characters, the width of the `kind` column.

## Modules

| Module    | Purpose                                              |
|-----------|------------------------------------------------------|
| `core`    | Exposed-independent model and rules                  |
| `exposed` | Runner and history table on top of Exposed (JDBC)    |
| `testing` | Test helpers, including the drift test               |

## Supported versions

| Exposed | Status                |
|---------|-----------------------|
| 1.0.0   | lowest supported      |
| 1.6.1   | current, newest verified |

| Platform | Requirement |
|----------|-------------|
| Kotlin   | 2.3 or newer |
| JVM      | 17 or newer  |

The code compiles against the lowest supported Exposed version, and the test suite also runs against
the current and the newest verified version. CI runs the tests on JVM 17 and 21.

## Databases

PostgreSQL, MySQL, MariaDB, SQLite and H2 are planned. Supported database versions will be declared
together with each dialect.

Integration tests run SQLite and H2 in process and the other databases in Docker containers; without
Docker those tests are skipped locally and fail in CI.

## Limitations

- JDBC only; R2DBC is not planned yet.
- Migrations can be loaded but not yet applied.
- Only `file:` and `jar:` classpath entries are tested for SQL files; a jar needs directory entries.
- Schema-qualified history table names are not supported.

## Building

```bash
./gradlew build
./gradlew test testCurrent testNewest
./gradlew integrationTest   # needs Docker for PostgreSQL, MySQL and MariaDB
```

See [CONTRIBUTING.md](CONTRIBUTING.md) for details.

## License

Apache License 2.0, see [LICENSE](LICENSE).
