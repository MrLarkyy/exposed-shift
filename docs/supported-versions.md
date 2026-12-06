# Supported versions

The versions of Exposed, Kotlin, the JVM and the databases that exposed-shift supports are listed in the
[Supported versions](../README.md#supported-versions) section of the README. This page explains how they are tested.

## Test policy

Both ends of each database range are tested; versions in between are expected to work. Older and newer versions are
not tested. The server databases (PostgreSQL, MySQL and MariaDB) are tested against both ends on every Exposed version
of the table.

The code compiles against the lowest supported Exposed version. The unit tests run with these Gradle test tasks:

| Task                 | Runs the unit tests against                                         |
|----------------------|---------------------------------------------------------------------|
| `test`               | The lowest supported Exposed version                                |
| `testCurrent`        | The current Exposed version                                         |
| `testNewest`         | The newest verified Exposed version                                 |
| `testEmbeddedLowest` | The oldest H2 and sqlite-jdbc drivers that are tested               |
| `integrationTest`    | PostgreSQL, MySQL and MariaDB in containers (needs Docker)          |

CI runs the tests on JVM 17 and 21. A scheduled workflow also runs the test suite against the newest Exposed 1.x
release every week. SQLite and H2 run in process in the unit tests; without Docker the container tests are skipped
locally and fail in CI. [CONTRIBUTING](../CONTRIBUTING.md) describes how a new version enters the catalog and the
table.

## SQLite

SQLite versions are versions of the sqlite-jdbc driver. 3.50.1.0 is the lowest sqlite-jdbc version tested: up to
3.49.1.0 a driver defect lets two connections that open the same new database file at once fail with
`SQLITE_CANTOPEN`, for example two runners creating the lock file together.

The same migration scenarios (apply, second run, baseline, failed migration, `repair`, validation) run on a SQLite
file database, a shared-cache in-memory SQLite database, an H2 in-memory database and an H2 file database. The
scenario with concurrent runners is skipped on in-memory SQLite, which has no migration lock.

With a plain `jdbc:sqlite::memory:` URL every connection gets its own empty database, so the history table created by
one connection is missing on the next (`no such table: schema_history`), and `Database.connect(url)` on that URL
fails the run. Use a connection pool that keeps exactly one connection, or a named shared-cache database such as
`jdbc:sqlite:file:app?mode=memory&cache=shared` and keep one connection open for as long as the database is needed,
because the database is dropped when its last connection closes. An in-memory SQLite database has no migration lock;
see [SQLite](locking-and-dirty-state.md#sqlite).

For the DDL limits of SQLite in a migration see [SQLite](writing-migrations.md#sqlite).

## H2

H2 2.2.220 is the lowest version tested, and the H2 migration lock needs it: older versions ignore
`FOR UPDATE NOWAIT`. See [H2](locking-and-dirty-state.md#h2).

## Drift testing

The drift check is tested on H2 and SQLite in process and on the oldest and the newest PostgreSQL, MySQL and MariaDB
of the table. It does not detect a changed column default on SQLite; see [Drift testing](drift-testing.md).

[Documentation index](README.md)
