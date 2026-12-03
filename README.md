# exposed-shift

[![CI](https://github.com/MrLarkyy/exposed-shift/actions/workflows/ci.yml/badge.svg)](https://github.com/MrLarkyy/exposed-shift/actions/workflows/ci.yml)

Versioned schema migrations for [JetBrains Exposed](https://github.com/JetBrains/Exposed) 1.x.

> **Status: pre-release, under development.** Nothing is published yet. Migrations can be defined and loaded
> (model, checksums, a registry of Kotlin and SQL migrations), but not yet applied to a database.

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
`.sql` are ignored, but every file of the directory, of any name, counts against the file limit. Every file ending in `.sql`, in any letter case, must match
`V<version>__<description>.sql`: an uppercase `V`, a version such as `2024.10.01`, two underscores, and a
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

## Limitations

- JDBC only; R2DBC is not planned yet.
- Migrations can be loaded but not yet applied.
- Only `file:` and `jar:` classpath entries are tested for SQL files; a jar needs directory entries.

## Building

```bash
./gradlew build
./gradlew test testCurrent testNewest
```

See [CONTRIBUTING.md](CONTRIBUTING.md) for details.

## License

Apache License 2.0, see [LICENSE](LICENSE).
