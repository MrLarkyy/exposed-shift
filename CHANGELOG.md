# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

- Project skeleton: the `core`, `exposed` and `testing` modules, binary compatibility
  validation, ktlint, and a continuous integration workflow.
- Supported versions: Exposed 1.0.0 to 1.6.1, Kotlin 2.3 or newer, JVM 17 or newer.
- Test lanes that run against the lowest, current and newest supported Exposed versions.
- Integration test infrastructure with containerised PostgreSQL, MySQL and MariaDB, and in-process SQLite and H2.
- Migration model in `core`: `MigrationVersion` (forms `1`, `1.2`, `2024.10.01`, numeric ordering, `1` equals
  `1.0`), `MigrationKind`, `Migration`, `MigrationSet` (ordered, rejects duplicate versions).
- Checksum algorithm v1 (public contract): SHA-256 over UTF-8 text after removing a leading BOM, converting
  CRLF and CR to LF, stripping trailing spaces and tabs per line and trailing line breaks; written as
  `v1:<hex>`.
- History table `schema_history`, layout 1 (public contract): columns `installed_rank`, `version`,
  `description`, `kind`, `checksum`, `applied_by`, `applied_at` (epoch milliseconds, UTC), `execution_time_ms` and
  `success`, with a layout marker row at `installed_rank` 0. The `core` module gains `HistoryEntry`; `exposed`
  now depends on `core`.
- Migration descriptions reject control, invisible format and line or paragraph separator characters and
  unpaired surrogates, including tag characters, so tag-sequence flag emoji are refused; error messages echo
  untrusted text escaped and cut to a short length.

### Added (Migration loading)

- `MigrationRegistry` and `MigrationRegistryBuilder` in `exposed`: an explicit registry of Kotlin migrations
  (`kotlin(version, description) { ... }`, body `JdbcTransaction.() -> Unit`) and SQL migrations, with no classpath
  scanning or reflection. Versions must be unique across sources. `exposed` depends on `core` and exposes its
  types in its public API.
- `SqlResourceLoader`, `SqlResourceLimits` and `SqlMigration` in `core`: SQL files from one named classpath
  location (`file:` and `jar:`; nested jar URLs are rejected with an error), named `V<version>__<description>.sql`, read as
  strict UTF-8 with limits on file size (1 MiB), file count (10,000), name length (255) and total size (64 MiB).
  Errors name the offending file.
- Stored-data contracts: the SQL file name pattern, and the checksum of a Kotlin migration,
  `MigrationChecksum.ofText("kotlin\n<version>\n<description>")`.
