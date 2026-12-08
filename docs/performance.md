# Performance

exposed-shift is meant to cost little at application start. The largest start-up cost is building the registry,
which reads and hashes every SQL file once. A run with nothing pending then reads the
history table in one short transaction, takes no migration lock and compares the checksum of
every applied migration with the registered one. Nothing is scanned and no reflection is used.

Back to the [documentation index](README.md). This page lists the time budgets, the numbers measured on one machine and where the allocation comes from.

## Budgets

A budget is an upper bound for a test or a benchmark. It is set well above what was measured, so it catches a
regression of an order of magnitude and does not fail on a slow machine. The budgets of the timing tests are checked
by the build when those tests run. The JMH budgets are reference values for the maintainers to compare benchmark runs
with; the build does not enforce them.

| Check | What it runs | Budget |
|---|---|---|
| `ShiftNoOpBenchmarkTest` | no-op `migrate()` over 200 applied migrations on H2, best of 5 after 3 warm-ups | 50 ms |
| `ShiftNoOpBenchmarkTest` | the same on SQLite (a file database) | 50 ms |
| `SqlResourceLoaderBenchmarkTest` | load 200 SQL files of 1 KiB from a directory, thread CPU time, best of 5 after one warm-up | 100 ms |
| `StartupBudgetTest` | no-op `migrate()` over 200 applied migrations on H2 after one warm-up | 2 s |
| `StartupBudgetTest` | build a registry of 200 SQL files and 200 Kotlin migrations | 2 s |
| `SchemaHistoryBenchmarkTest` | read 10 000 history rows in one transaction on H2 | 3 s |
| `SchemaHistoryBenchmarkTest` | the same read must take less than 25 times the read of 1 000 rows (a linear-growth check) | 25 x the 1 000-row time |
| `MigrationBenchmarkTest` | assemble a set of 10 000 shuffled migrations | 2 s |
| `MigrationBenchmarkTest` | checksum 5 MiB of SQL text | 2 s |
| `MysqlStatementSplitterBenchmarkTest` | split a 1 MiB `DELIMITER` script of about 25 000 statements | 500 ms |
| `MysqlStatementSplitterBenchmarkTest` | split a `DELIMITER` script of 50 000 short statements | 500 ms |
| `MysqlStatementSplitterBenchmarkTest` | refuse a 1 MiB unterminated string | 500 ms |
| `SchemaDriftScaleTest` | compare one table of 400 columns with its live schema on H2, after one warm-up | 5 s |
| `ChecksumBenchmark.ofText`, 1 KiB | JMH average time, allocation | 21 us, 5984 B |
| `ChecksumBenchmark.ofText`, 64 KiB | JMH average time, allocation | 1188 us, 263712 B |
| `LoaderBenchmark.load` | JMH, 200 SQL files of 1 KiB | 191 ms |
| `MigrationSetBenchmark.of` | JMH, a set of 200 shuffled migrations | 76 us |
| `NoOpRunBenchmark.migrate`, H2 | JMH, no-op run over 200 applied migrations | 1 ms |
| `NoOpRunBenchmark.migrate`, SQLite | JMH, no-op run over 200 applied migrations | 4 ms |
| `RegistryBuildBenchmark.build` | JMH, registry of 200 SQL files and 200 Kotlin migrations | 293 ms |

The JMH budgets are about two to three times the first measurement, rounded up (the no-op run budgets, 1 ms on H2 and 4 ms on SQLite, are 2.8 and 2.2 times
the measurement, because the error bars of these runs are wide);
the allocation budgets are twice the measured bytes per operation. They are kept in `core/src/jmh/budgets.json` and `exposed/src/jmh/budgets.json`. The tests tagged
as benchmarks run only in `benchmarkTest`; `StartupBudgetTest` is not tagged and runs with the normal `test` task. The
JMH benchmarks run on request.

## Measured numbers

Measured on an Intel Core i7-13700F (16 cores, 24 threads), Windows 11, JDK 17, exposed-shift commit `cc3089d`,
4 December 2026. Numbers vary by machine and are not a guarantee.

| Benchmark | Average time | Allocated per operation |
|---|---|---|
| `MigrationChecksum.ofText`, 1 KiB | 6.72 us | 2992 B |
| `MigrationChecksum.ofText`, 64 KiB | 396 us | 131856 B |
| `MigrationSet.of`, 200 migrations | 25.13 us | 1488 B |
| `SqlResourceLoader.load`, 200 files of 1 KiB | 63.48 ms | 3565975 B |
| `MigrationRegistry.build`, 200 SQL files and 200 Kotlin migrations | 97.57 ms | 4148671 B |
| no-op `migrate()`, H2, 200 applied | 0.358 ms | 407217 B |
| no-op `migrate()`, SQLite, 200 applied | 1.78 ms | 483440 B |

The no-op rows were measured on the same machine and JDK as the table, with JMH (5 measured iterations),
on commit `13bfe15`. The error bars are wide (about 0.3 ms on H2 and 0.65 ms on SQLite), so the budgets for these
rows leave more headroom than for the others.

## Where allocation comes from

- **Checksum.** `MigrationChecksum.ofText` makes one copy of the text with the line endings and trailing spaces
  normalised and one UTF-8 byte array of that copy, then a digest and a hex string of fixed size. Allocation therefore
  grows with the text: from the two measurements about 2.0 bytes per character plus about 950 bytes per call for the
  digest and the hex string.
- **No-op run.** The history rows are read once per run and each row becomes one entry object. From reading the code,
  not measured per site, the 392653 bytes (H2) and 484766 bytes (SQLite) per run for 200 rows are dominated by the
  result set and the 200 entries, not by the checksum comparison.

## Reflection and libraries

`core` depends on the Kotlin standard library only. `exposed` depends on `exposed-core` and `exposed-jdbc` and on
the JDBC driver you bring. The only class loader use is `SqlResourceLoader`, which reads the SQL files you point it at
through a class loader (by default the thread context class loader, or the loader of its own class if there is none). Migrations are discovered through the registry you
build, never by scanning.

## Running the checks

```
./gradlew benchmarkTest
./gradlew :core:jmh :exposed:jmh
./gradlew :core:jmh -PjmhIncludes=Checksum
```

`benchmarkTest` runs the quick timing budgets. The JMH tasks write their results to `build/reports/jmh` of each
module; `-PjmhIncludes=<regex>` limits the run to the matching benchmarks.
