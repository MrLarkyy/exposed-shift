# Documentation

The pages in reading order. Back to the [project README](../README.md).

1. [Getting started](getting-started.md): install the modules, add a first migration and run it.
2. [Writing migrations](writing-migrations.md): versions, checksums, SQL files, Kotlin migrations, validation rules and
   notes per database.
3. [Configuration](configuration.md): the options of `Shift.configure` and the history table.
4. [Locking and dirty state](locking-and-dirty-state.md): the migration lock, failed migrations and `repair`.
5. [Baseline](baseline.md): starting exposed-shift on a database that already has a schema.
6. [Drift testing](drift-testing.md): check in a test that the migrations build the schema your Exposed tables describe.
7. [Supported versions](supported-versions.md): how the supported versions are tested, and notes on SQLite and H2.
8. [Troubleshooting](troubleshooting.md): exceptions and messages, with their causes.
9. [Performance](performance.md): time budgets and measured numbers.
