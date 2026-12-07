# Getting started

This page installs exposed-shift, adds a first migration and runs it. The other pages go deeper:
[Writing migrations](writing-migrations.md), [Configuration](configuration.md),
[Locking and dirty state](locking-and-dirty-state.md), [Baseline](baseline.md) and [Drift testing](drift-testing.md).

## Installation

exposed-shift is on Maven Central under the group `io.github.mrlarkyy`; no extra repository is needed:

```kts
dependencies {
    implementation("io.github.mrlarkyy:exposed-shift-exposed:0.1.0")
    testImplementation("io.github.mrlarkyy:exposed-shift-testing:0.1.0")
}
```

To use an unreleased build, run `./gradlew publishToMavenLocal` and add `mavenLocal()` to the `repositories` of the
consuming project. The artifacts are installed in the local Maven repository with the version from `gradle.properties`.

| Artifact                | Use it for                         |
|-------------------------|------------------------------------|
| `exposed-shift-exposed` | The runner and history table       |
| `exposed-shift-testing` | The drift test, in test code       |
| `exposed-shift-core`    | The model, pulled in by the others |

Add the JDBC driver of your database as well (the examples use H2). The supported Exposed, Kotlin, JVM and database
versions are listed under [Supported versions](../README.md#supported-versions).

## Modules

| Module    | Artifact                | Purpose                                           |
|-----------|-------------------------|---------------------------------------------------|
| `core`    | `exposed-shift-core`    | Exposed-independent model and rules               |
| `exposed` | `exposed-shift-exposed` | Runner and history table on top of Exposed (JDBC) |
| `testing` | `exposed-shift-testing` | Test helpers, including the drift test            |

## The first migration

Put SQL files such as `V1__create_users.sql` in `src/main/resources/db/migration`. The file name is
`V<version>__<description>.sql`; see [Loading migrations](writing-migrations.md#loading-migrations) for the rules.

## Running migrations

`database` is an Exposed `Database`. `migrate()` creates the history table if needed, checks the history against the
registry and applies every pending migration in version order.

```kotlin
val registry = MigrationRegistry.build { sql("db/migration") }
val result = Shift.configure(database, registry).migrate()
println("Applied ${result.applied.size} migrations")
```

The imports are `org.jetbrains.exposed.v1.jdbc.Database`,
`io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry` and
`io.github.mrlarkyy.exposedshift.exposed.runner.Shift`.

Each migration runs in its own transaction. On PostgreSQL and SQLite its history row is written in that transaction;
on H2, MySQL and MariaDB, which commit DDL at once, the row is written first and set to successful afterwards (see
[Failure behaviour](locking-and-dirty-state.md#failure-behaviour)). Call `migrate()` outside a transaction: inside one
it throws `IllegalStateException`. Options such as the history table name and the lock timeout are described in
[Configuration](configuration.md).

`migrate()` returns a `ShiftResult`:

| Property               | Meaning                                                                  |
|------------------------|--------------------------------------------------------------------------|
| `applied`              | Migrations this run applied, in order                                    |
| `skipped`              | Registered migrations an earlier run already applied                     |
| `ignoredBelowBaseline` | Registered migrations at or below the baseline; neither run nor verified |
| `baseline`             | The baseline in effect, or `null`                                        |
| `baselineRecorded`     | Whether this run wrote the baseline row                                  |
| `duration`             | How long the run took                                                    |

[Documentation index](README.md)
