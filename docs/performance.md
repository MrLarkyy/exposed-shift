# Performance

exposed-shift is meant to cost little at application start. A run with nothing pending takes the migration lock,
reads the history table once and compares the checksum of every applied migration with the registered one. Nothing
is scanned and no reflection is used.

This page lists the time budgets the repository enforces, the numbers measured on one machine and where the
allocation comes from.

## Budgets

A budget is an upper bound that a test or a benchmark checks. It is set well above what was measured, so it catches a
regression of an order of magnitude and does not fail on a slow machine.

| Check | What it runs | Budget |
|---|---|---|
| `ShiftNoOpBenchmarkTest` | no-op `migrate()` over 200 applied migrations on H2, best of 5 after 3 warm-ups | 100 ms |
| `ShiftNoOpBenchmarkTest` | the same on SQLite (a file database) | 250 ms |
| `SqlResourceLoaderBenchmarkTest` | load 200 SQL files of 1 KiB from a directory, best of 5 | 100 ms |
| `StartupBudgetTest` | no-op `migrate()` over 200 applied migrations on H2 after one warm-up | 2 s |
| `StartupBudgetTest` | build a registry of 200 SQL files and 200 Kotlin migrations | 2 s |
| `ChecksumBenchmark.ofText`, 1 KiB | JMH average time, allocation | 21 us, 5984 B |
| `ChecksumBenchmark.ofText`, 64 KiB | JMH average time, allocation | 1188 us, 263712 B |
| `LoaderBenchmark.load` | JMH, 200 SQL files of 1 KiB | 191 ms |
| `MigrationSetBenchmark.of` | JMH, a set of 200 shuffled migrations | 76 us |
| `NoOpRunBenchmark.migrate`, H2 | JMH, no-op run over 200 applied migrations | 2.5 ms |
| `NoOpRunBenchmark.migrate`, SQLite | JMH, no-op run over 200 applied migrations | 19 ms |
| `RegistryBuildBenchmark.build` | JMH, registry of 200 Kotlin migrations | 293 ms |

The JMH budgets are three times the first measurement, rounded up; the allocation budgets are twice the measured
bytes per operation. They are kept in `core/src/jmh/budgets.json` and `exposed/src/jmh/budgets.json`. The tests tagged
as benchmarks and the two startup tests run with the normal test tasks; the JMH benchmarks run on request.

## Measured numbers

Measured on an Intel Core i7-13700F (16 cores, 24 threads), Windows 11, JDK 17, exposed-shift commit `cc3089d`,
4 December 2026. Numbers vary by machine and are not a guarantee.

| Benchmark | Average time | Allocated per operation |
|---|---|---|
| `MigrationChecksum.ofText`, 1 KiB | 6.72 us | 2992 B |
| `MigrationChecksum.ofText`, 64 KiB | 396 us | 131856 B |
| `MigrationSet.of`, 200 migrations | 25.13 us | 1488 B |
| `SqlResourceLoader.load`, 200 files of 1 KiB | 63.48 ms | 3565975 B |
| `MigrationRegistry.build`, 200 Kotlin migrations | 97.57 ms | 4148671 B |
| no-op `migrate()`, H2, 200 applied | 0.814 ms | 396627 B |
| no-op `migrate()`, SQLite, 200 applied | 6.08 ms | 544887 B |

The quick timing tests measured a best of 3 ms on H2 and 9 ms on SQLite for the same no-op run.

## Where allocation comes from

- **Checksum.** `MigrationChecksum.ofText` makes one copy of the text with the line endings and trailing spaces
  normalised and one UTF-8 byte array of that copy, then a digest and a hex string of fixed size. Allocation therefore
  grows with the text: about 3 bytes per character for a 1 KiB file and 2 bytes per character for a 64 KiB file, plus
  a constant part for the digest.
- **No-op run.** The history table is read once per run and each history row becomes one entry object, so the 396627
  bytes (H2) and 544887 bytes (SQLite) per run for 200 rows are dominated by the result set and the 200 entries, not
  by the checksum comparison.

## Reflection and libraries

`core` depends on the Kotlin standard library only. `exposed` depends on `exposed-core` and `exposed-jdbc` and on
the JDBC driver you bring. The only class loader use is `SqlResourceLoader`, which reads the SQL files you point it at
through a class loader (the loader of its own class by default). Migrations are discovered through the registry you
build, never by scanning.

## Running the checks

```
./gradlew benchmarkTest
./gradlew :core:jmh :exposed:jmh
./gradlew :core:jmh -PjmhIncludes=Checksum
```

`benchmarkTest` runs the quick timing budgets. The JMH tasks write their results to `build/reports/jmh` of each
module; `-PjmhIncludes=<regex>` limits the run to the matching benchmarks.
