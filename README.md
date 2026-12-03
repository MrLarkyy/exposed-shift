# exposed-shift

[![CI](https://github.com/MrLarkyy/exposed-shift/actions/workflows/ci.yml/badge.svg)](https://github.com/MrLarkyy/exposed-shift/actions/workflows/ci.yml)

Versioned schema migrations for [JetBrains Exposed](https://github.com/JetBrains/Exposed) 1.x.

> **Status: pre-release, under development.** Nothing is published yet and this version contains no
> migration logic. The repository currently holds the build skeleton only.

## Planned features

- Ordered, versioned migrations with a deterministic order
- Checksums of applied migrations, verified on every run
- Refusal to run against a database that is newer than the application (downgrade)
- Baselining of existing databases
- A lock per database dialect so that only one runner migrates at a time
- Dirty state: a migration that failed half-way is recorded and reported, never retried blindly
- A `schema_history` table recording what was applied
- A drift test that compares the live schema with the Exposed table definitions

Usage will be described here once the first migration logic lands.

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
- No migration logic in this version.

## Building

```bash
./gradlew build
./gradlew test testCurrent testNewest
```

See [CONTRIBUTING.md](CONTRIBUTING.md) for details.

## License

Apache License 2.0, see [LICENSE](LICENSE).
