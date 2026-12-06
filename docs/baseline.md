# Baseline

A database that already has a schema but no history table can start at a baseline: the first run records one row of
kind `BASELINE` and ignores every migration up to and including that version.

```kotlin
val registry =
    MigrationRegistry.build {
        sql("db/migration")
        kotlin("2", "create items") { SchemaUtils.create(Items) }
    }
val shift = Shift.configure(database, registry) { baseline("1", "schema created by hand") }
val result = shift.migrate()
```

Here version 1 is ignored and only version 2 is applied. The description defaults to `baseline`. The baseline is
refused if the history already holds migration rows, or a baseline row of another version. A baseline row that is
already in the history is honoured even if the configuration no longer names it. Migrations at or below the baseline
are not verified on later runs and are reported in `ignoredBelowBaseline` (see
[Getting started](getting-started.md#running-migrations)).

The baseline row is part of the history table; see [Configuration](configuration.md#history-table) for how it is
stored.

[Documentation index](README.md)
