# exposed-shift

[![CI](https://github.com/MrLarkyy/exposed-shift/actions/workflows/ci.yml/badge.svg)](https://github.com/MrLarkyy/exposed-shift/actions/workflows/ci.yml)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)

Versioned schema migrations for [JetBrains Exposed](https://github.com/JetBrains/Exposed) 1.x. Write migrations as SQL
files or Kotlin code, and exposed-shift applies them in order, records them in a history table and refuses to run when
the history and the application disagree.

> **Status: first release, 0.1.0.** Published to Maven Central as `gg.aquatic:exposed-shift-*`. The migration scenarios run on PostgreSQL,
> MySQL and MariaDB in the integration tests (in containers, at the oldest and the newest supported version of each)
> and on SQLite and H2 in the unit tests. R2DBC is not available yet. See [Limitations](#limitations).

## Features

- Ordered, versioned migrations with a deterministic order
- Checksums of applied migrations, verified on every run
- Refusal to run against a database that is newer than the application (downgrade)
- Baselining of existing databases
- A `schema_history` table recording what was applied
- One migration lock per run, with a timeout, on PostgreSQL, MySQL, MariaDB, SQLite and H2 (not on in-memory SQLite)
- Dirty state: a migration that failed half-way is blocked and reported, never retried blindly, and cleared with `repair`
- A drift test that compares the migrated schema with the Exposed table definitions, in the `testing` module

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
| PostgreSQL | 13            | 19            |
| MySQL      | 5.7           | 9.7           |
| MariaDB    | 10.6          | 12.3          |
| H2         | 2.2.220       | 2.5.252       |
| SQLite     | 3.50.1.0      | 3.54.1.0      |

Both ends of each database range are tested; versions in between are expected to work. Older and newer versions
are not tested. The server databases are tested against both ends on every Exposed version above.

The drift check works around two things in how Exposed reads live columns: it does not escape `_` and `%` in a table
name, and it cannot read a table declared with backticks on MySQL and MariaDB. Tests pin both on both Exposed
versions above (1.0.0 and 1.6.1), so a release that changes either is noticed.

The code compiles against the lowest supported Exposed version, and the test suite also runs against
the current and the newest verified version. CI runs the tests on JVM 17 and 21. A scheduled workflow also runs the
test suite against the newest Exposed 1.x release every week; CONTRIBUTING describes how a new version enters the
catalog and this table.

SQLite versions are versions of the sqlite-jdbc driver. The unit tests run against the newest versions and, in a
separate test task, against the oldest ones. 3.50.1.0 is the lowest sqlite-jdbc version tested: up to 3.49.1.0 a driver
defect lets two connections that open the same new database file at once fail with `SQLITE_CANTOPEN`, for example two
runners creating the lock file together.

## Installation

exposed-shift is on Maven Central, group `gg.aquatic`, version `0.1.0`:

```kts
dependencies {
    implementation("gg.aquatic:exposed-shift-exposed:0.1.0")
    testImplementation("gg.aquatic:exposed-shift-testing:0.1.0")
}
```

To try an unreleased change, build from source and install it with `./gradlew publishToMavenLocal`; see
[Getting started](docs/getting-started.md#installation). The artifacts:

| Artifact                | Use it for                         |
|-------------------------|------------------------------------|
| `exposed-shift-exposed` | The runner and history table       |
| `exposed-shift-testing` | The drift test, in test code       |
| `exposed-shift-core`    | The model, pulled in by the others |

## Quick start

Put SQL files such as `V1__create_users.sql` in `src/main/resources/db/migration` and add the JDBC driver of your
database (the example uses H2). Then run the migrations at startup:

```kotlin
val database = Database.connect("jdbc:h2:mem:app;DB_CLOSE_DELAY=-1")
val registry = MigrationRegistry.build { sql("db/migration") }
val result = Shift.configure(database, registry).migrate()
println("Applied ${result.applied.size} migrations")
```

The imports are `org.jetbrains.exposed.v1.jdbc.Database`,
`io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry` and
`io.github.mrlarkyy.exposedshift.exposed.runner.Shift`.

## Documentation

The [documentation index](docs/README.md) lists the pages in reading order:

1. [Getting started](docs/getting-started.md)
2. [Writing migrations](docs/writing-migrations.md)
3. [Configuration](docs/configuration.md)
4. [Locking and dirty state](docs/locking-and-dirty-state.md)
5. [Baseline](docs/baseline.md)
6. [Drift testing](docs/drift-testing.md)
7. [Supported versions](docs/supported-versions.md)
8. [Troubleshooting](docs/troubleshooting.md)
9. [Performance](docs/performance.md)

## Limitations

- JDBC only; R2DBC is not available yet.
- A run whose Kotlin migrations call Exposed schema APIs (`SchemaUtils`, `Table.exists`) must not overlap with any
  other run on the same `Database`; on H2, MySQL and MariaDB the failed run leaves a failed history row that needs
  `repair()`. See [Threads and connections](docs/locking-and-dirty-state.md#threads-and-connections).
- The SQLite lock excludes nothing on an in-memory or temporary database; see
  [SQLite](docs/locking-and-dirty-state.md#sqlite).
- The H2 lock needs H2 2.2.220 or newer. The locks of PostgreSQL, MySQL, MariaDB and H2 each need one pool connection per
  running `migrate()` or `repair()` plus one; see [Threads and connections](docs/locking-and-dirty-state.md#threads-and-connections)
  and [H2](docs/locking-and-dirty-state.md#h2).
- SQLite has limited `ALTER TABLE`, ignores `PRAGMA foreign_keys` and rejects `VACUUM` in a transactional migration; see
  [SQLite](docs/writing-migrations.md#sqlite).
- H2, MySQL and MariaDB commit DDL at once, so a failed migration may be partly applied; see
  [Failure behaviour](docs/locking-and-dirty-state.md#failure-behaviour).
- PostgreSQL runs a migration in a transaction, so `CREATE INDEX CONCURRENTLY` fails unless the migration opts out
  of the transaction, which gives up the rollback; see
  [Running a migration outside a transaction](docs/writing-migrations.md#running-a-migration-outside-a-transaction).
- On MySQL and MariaDB a SQL file with several statements runs statement by statement and needs no
  `allowMultiQueries` in the JDBC URL; a file that creates a stored program (or a MariaDB compound statement such as `BEGIN NOT ATOMIC` or `IF`)
  together with other statements still does, unless it uses the `DELIMITER` command. See
  [MySQL and MariaDB](docs/writing-migrations.md#mysql-and-mariadb).
- A history table created by an earlier version on MySQL or MariaDB may use a character set such as `latin1`; see
  [Character set on MySQL and MariaDB](docs/configuration.md#character-set-on-mysql-and-mariadb).
- SQL files in a jar nested more than one level deep, and in Spring Boot jars without directory entries, cannot be
  read (a local jar that a `URLClassLoader` names itself may lack them); the
  Spring Boot 2.x-3.1 jar form is tested only with generated jars; see [Jars and Spring Boot](docs/writing-migrations.md#jars-and-spring-boot).
- On SQLite the drift check compares column types by affinity only, so a changed length or a spelling that SQLite
  stores alike (`INT` for `BIGINT`, `INTEGER` for `BOOLEAN`) is not reported, while `BLOB` for `uuid` or `DATE` for
  Exposed's `TEXT` dates is; `ignoreColumnTypes("table.column")` accepts such a type for one column. See
  [What is tested](docs/drift-testing.md#what-is-tested).
- On MySQL, MariaDB and H2 `ignoreColumnTypes` has no effect, because Exposed restates the whole column in one
  statement; use `ignoreColumns("table.column")` there. See
  [What is tested](docs/drift-testing.md#what-is-tested).
- A schema-qualified history table (`schema.table`) is not supported on SQLite, and H2 refuses one whose table part is a keyword that it folds differently (such as `public.order`); see [History table](docs/configuration.md#history-table).
- The drift check compares a declared table in another schema with that schema, but does not list the undeclared
  tables of that schema as unexpected (only the current schema is scanned for those). On SQLite such a schema is a
  database attached to the connection, and `ATTACH` is per connection: attach it on every connection (for example in
  `setupConnection`), otherwise its tables are reported as missing. Ignore entries name a table without its schema, so
  they apply to a table of that name in every schema. Exposed reads only `main` and `temp` there, so no
  statements (indexes, foreign keys) are listed for a table of an attached database. `check` refuses a database in
  which a declared table already exists in another schema (an attached database on SQLite, another database on
  MySQL and MariaDB); use a new database or schema, since an ignored table is not compared. On MySQL and MariaDB a declared table name wrapped in backticks is
  compared by its columns, but Exposed cannot read such a table, so no statements are listed for it. See
  [Table names and schemas](docs/drift-testing.md#table-names-and-schemas).
- Live columns are read by the exact table name, so a declared name with `_` or `%` is not confused with a look-alike
  table (`a_b` and `aXb`). The statements Exposed generates for the look-alike tables are filtered only for
  `ALTER TABLE ... DROP COLUMN` of a column that the exact table does not have; other statements Exposed generates from
  such a comparison are kept as it reports them. This holds on every supported Exposed version.
- A table declared with a dot inside quotes (`Table("\"my.table\"")`) is one table named `my.table`, compared by its
  columns; `ignoreTables("my.table")` without quotes is still refused, because it reads as a schema and a table.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) for building and testing, [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md) for how we
work together and [SECURITY.md](SECURITY.md) for reporting a vulnerability.

## License

Apache License 2.0, see [LICENSE](LICENSE).
