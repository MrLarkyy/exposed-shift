# Writing migrations

This page covers how migrations are named and versioned, where they are loaded from, how they are checked before a
run, and what to watch for in the SQL of each database.

## Versions and checksums

Migration versions are dot-separated numbers such as `1`, `1.2` or `2024.10.01`. They are compared numerically,
segment by segment, so `1.9` comes before `1.10`. A missing segment counts as zero, so `1`, `1.0` and `1.0.0` are the
same version, as are `2024.10.01` and `2024.10.1`, and two migrations whose versions are equal are rejected as
duplicates. Gaps between versions are allowed.

The checksum of a migration is part of the compatibility contract and is written as `v1:` followed by 64 lowercase
hex digits. Algorithm v1 is SHA-256 over the UTF-8 text of the migration after:

- removing a leading byte order mark,
- converting `\r\n` and a lone `\r` to `\n`,
- removing trailing spaces and tabs from every line,
- removing line breaks at the end of the text.

Nothing else is normalised, so the value is the same on every platform. A different algorithm would use a new prefix
and never change `v1` values.

## Loading migrations

Migrations come from an explicit registry. Nothing is found by scanning the classpath or by reflection: only the SQL
location and the Kotlin migrations named in the `build` block exist.

```kotlin
val registry =
    MigrationRegistry.build {
        sql("db/migration")
        kotlin("2", "create items") { SchemaUtils.create(Items) }
    }
```

`registry.migrationSet` is the ordered `MigrationSet` with a checksum for each migration. Versions must be unique
across both sources (`1` and `1.0` are the same version), otherwise `build` fails naming both origins. Calling the
builder after `build` has returned throws `IllegalStateException`.

### SQL files

`sql(location)` reads the files directly inside one classpath directory (`db/migration` or `db/migration/`; no
`classpath:` prefix, no `..`, no leading `/`). Subdirectories and files that do not end in `.sql` are ignored, but
every file of the directory, of any name, counts against the file limit. Every file ending in `.sql`, in any letter
case, must match `V<version>__<description>.sql`: an uppercase `V`, a version such as `2024.10.01`, two underscores,
and a description in which each `_` becomes a space (`V2__add_users.sql` is "add users"). The text is read as strict
UTF-8, a leading byte order mark is removed, and the checksum is the v1 checksum of the text. A file that is empty,
badly named, not valid UTF-8 or over a limit fails with an error naming the file, as does a location without any
migration. The name pattern is a stable contract.

| Limit               | Default |
|---------------------|---------|
| size of one file    | 1 MiB   |
| files in a location | 10,000  |
| file name length    | 255     |
| total size of files | 64 MiB  |

Pass `SqlResourceLimits(...)` to `sql(location, limits)` to change them.

### Jars and Spring Boot

Only `file:` and `jar:` classpath entries are supported. These shapes are read:

- a plain jar (`jar:file:lib.jar!/db/migration`);
- the application's own classes in a Spring Boot executable jar, in both URL forms Spring Boot uses
  (`jar:file:app.jar!/BOOT-INF/classes!/db/migration` and, from Spring Boot 3.2,
  `jar:nested:/app.jar/!BOOT-INF/classes/!/db/migration`);
- a dependency jar in `BOOT-INF/lib` of such a jar, in both forms
  (`jar:file:app.jar!/BOOT-INF/lib/dep.jar!/db/migration` and
  `jar:nested:/app.jar/!BOOT-INF/lib/dep.jar!/db/migration`).

The conditions are the same everywhere: the outer jar is a local file, nothing is extracted, and the limits above
apply. The jar contains an entry for the directory itself (Gradle, Maven and the Spring Boot plugins write them). The
one exception is a jar that a `URLClassLoader` (such as the loader of a Spigot or Paper plugin) names itself as a
local file: it may have no directory entries and is searched by entry-name prefix, its parents' jars are not. A
Spring Boot jar, or a dependency jar in `BOOT-INF/lib`, without directory entries is not found. A dependency jar in
`BOOT-INF/lib` is read through the jar connection that the Spring Boot launcher returns for its URL.

When the same location exists in several roots, for example in the application's own classes and in a dependency
jar, the files of all roots are merged. A file name that appears in two roots, or two files with the same version, is
an error naming both, so a dependency's migration is never skipped silently; give the application's own migrations
versions that no dependency uses.

The `jar:nested:` form is tested with a real Spring Boot 4.0 launcher: a sample application started with `java -jar`
applies migrations from its own classes and from a dependency jar. The older
`jar:file:app.jar!/BOOT-INF/lib/dep.jar!/` form, used up to Spring Boot 3.1, is tested only with generated jars and a
fake class loader. A jar nested more than one level deep is not read and fails with an error.

### Kotlin migrations

`kotlin(version, description) { ... }` takes a body that runs in a transaction, where `SchemaUtils` or raw SQL can be
used. The code of a body cannot be read, so its checksum is `MigrationChecksum.ofText("kotlin\n<version>\n<description>")`
with the version as written. This identity text is a stable contract. A change to the body of an applied migration is
not detected: change the description or add a new version instead.

`kotlinWithoutTransaction(version, description) { ... }` is the same without the transaction; see
[Running a migration outside a transaction](#running-a-migration-outside-a-transaction). Its checksum is
`MigrationChecksum.ofText("kotlin\n<version>\n<description>\nno-transaction")`, so switching an applied migration
between the two forms fails validation.

### Running a migration outside a transaction

Some statements cannot run inside a transaction, such as `CREATE INDEX CONCURRENTLY` on PostgreSQL or `VACUUM` on
PostgreSQL and SQLite. A migration can opt out of the transaction. A SQL file does so with the directive
`-- shift:no-transaction` in its header, the leading blank and `--` comment lines before the first statement:

```sql
-- shift:no-transaction
CREATE INDEX CONCURRENTLY orders_customer_id ON orders (customer_id);
```

A Kotlin migration does so with `kotlinWithoutTransaction`:

```kotlin
kotlinWithoutTransaction("12", "index orders by customer") {
    exec("CREATE INDEX CONCURRENTLY orders_customer_id ON orders (customer_id)")
}
```

Rules for the directive:

- It is the only directive; its name is `no-transaction`, written as `-- shift:no-transaction` (whitespace is
  required after `--`, because MySQL and MariaDB read `--` as a comment only then) on its own line of at most 64
  characters, once, within the first 32 lines and 4096 characters of the file.
- A file with an unknown `-- shift:` name, a repeated directive, a directive that is too long or too far down, a
  directive without whitespace after `--` (a non-ASCII space such as U+00A0 is not whitespace here), or a
  `-- shift:` line after the header (after a statement or a `/* */` comment) is rejected when the registry is built,
  with an `IllegalArgumentException` that names the file and quotes the line shortened. None of the files of that
  location is registered.
- The file text is run and checksummed unchanged, so the directive is part of the checksum only of the files that use
  it, and the checksum of every other file stays the same.

What changes for an opted-out migration, on every database:

- Each statement commits at once. Do not call `commit()` or `rollback()` in a Kotlin body.
- A failure cannot be rolled back. The changes made before the failure may stay, the history row stays
  `success = false`, the message says that the migration ran outside a transaction, and the next run is refused until
  you check the database and call `Shift.repair`. This is the behaviour of H2, MySQL and MariaDB for every migration; see
  [Failure behaviour](locking-and-dirty-state.md#failure-behaviour).
- The migration lock is held for the whole run, as for every migration.
- Keep such a migration small: a statement that refuses a transaction block must be alone in its opted-out file. On
  PostgreSQL a file with several statements is run as one implicit transaction, which fails for
  `CREATE INDEX CONCURRENTLY` and rolls back the other statements of the file. Put that statement in a file of its own
  and the rest in a normal migration.

## Validation rules

Before anything is applied, `migrate()` checks the history. A violation throws `MigrationValidationException` naming
the version and nothing is changed. A row with `success = false` blocks the run, whatever its version, until it is
repaired (see [Recovering from a failed migration](locking-and-dirty-state.md#recovering-from-a-failed-migration)).

- An applied migration must have the same checksum, kind and description (compared after Unicode NFC normalisation) as
  its registered counterpart.
- An applied version that the registry does not know fails: as a downgrade (the database is newer than the
  application) if it is above the highest registered version, otherwise as a missing migration.
- A pending migration whose version is lower than the highest applied version fails as out of order.
- A baseline row must be the first migration row and there can be only one; otherwise the history is corrupt. A
  baseline row whose checksum does not match its version and description is refused as corrupt history.

Messages quote text from the history and from migration files escaped and shortened, and never contain the JDBC URL.

## SQL notes per database

### SQLite

SQLite DDL limits that matter in a migration:

- `ALTER TABLE` can rename a table or column and add or drop a column. An added column cannot be a `PRIMARY KEY` or
  `UNIQUE`, and a `NOT NULL` column needs a non-`NULL` default. To change anything else, rebuild the table in one
  migration: create the new table, copy the rows, drop the old table and rename the new one. The migration runs in one
  transaction, so a failure leaves the old table. `DROP COLUMN` is refused for a `PRIMARY KEY` or `UNIQUE` column, an
  indexed column, a column in a foreign key or a `CHECK` constraint, a generated column, and a column that a view or
  trigger uses; rebuild the table for those too.
- `PRAGMA foreign_keys = OFF` has no effect inside a migration, because it runs in a transaction: where the
  connection has enabled foreign keys they stay enforced, and a migration that relies on turning them off fails.
  SQLite enforces foreign keys only on a connection that enabled them (the default is off), so set
  `PRAGMA foreign_keys = ON` in the connection setup if you want them checked.
- `VACUUM` cannot run inside a transaction, so a migration containing it fails and leaves no history row, unless the
  migration opts out of the transaction (see
  [Running a migration outside a transaction](#running-a-migration-outside-a-transaction)). Then it runs, and a failure
  leaves a failed history row.

A SQL file with several statements runs completely in the migration's transaction, so a failing statement rolls back
the whole file. For in-memory SQLite see [Supported versions](supported-versions.md).

### MySQL and MariaDB

A SQL file with several statements is split at its semicolons and sent to the server one statement at a time, so the
JDBC URL needs no `allowMultiQueries` flag. The split understands `'…'`, `"…"` and `` `…` `` quoting (a doubled quote
and, inside a string, a backslash escape), the comments `#`, `-- ` and `/* … */`, and executable comments
(`/*! … */`, `/*M! … */`), which stay with their statement; as on the server, a quoted string or name inside an
executable comment may hold a `*/` without ending the comment. The checksum is still taken over the whole file, so
splitting changes nothing for a migration that is already applied.

If a statement fails, the statements before it have already run and, as these databases commit DDL at once, stay
applied; the failed row stays until `repair` (see
[Recovering from a failed migration](locking-and-dirty-state.md#recovering-from-a-failed-migration)).
`MigrationFailedException.line` is the exact line where the failing statement starts.

#### The DELIMITER command

A file can use the `mysql` client command `DELIMITER` to change the character sequence that ends a statement. The
file is then split exactly at the active delimiter, so a stored program with semicolons in its body is one statement
and needs no `allowMultiQueries`, even next to other statements:

```sql
CREATE TABLE audit (id INT PRIMARY KEY, note VARCHAR(100));

DELIMITER //
CREATE PROCEDURE add_note(IN n VARCHAR(100))
BEGIN
  INSERT INTO audit VALUES (1, n);
  UPDATE audit SET note = n WHERE id = 1;
END//
DELIMITER ;

INSERT INTO audit VALUES (2, 'done');
```

The rules:

- `DELIMITER` is the first token of a line (case does not matter) and stands between two statements, never inside
  one. The rest of the line is the new delimiter; `DELIMITER ;` restores the semicolon. The command line belongs to
  no statement and is not sent to the server. The word at the start of a statement anywhere else (`END// DELIMITER ;`,
  `SELECT 1; DELIMITER //`) or without a blank after it (`DELIMITER;`) refuses the file, because no SQL statement
  starts with it. Inside a statement, as in `SELECT a, delimiter FROM t`, it is a name.
- The delimiter is 1 to 15 characters, without letters, digits, blanks, quotes, a backslash or the start of a comment
  (`#`, `--`, `/*`). A lone `/` or `-` is refused too, because it would cut every `/* */` and `--` comment.
- The command line ends at a line feed. A lone carriage return (an old Mac line end) inside it refuses the file;
  use LF or CRLF.
- A delimiter inside a string, a quoted name or a comment is text, and an executable comment (`/*! … */`,
  `/*M! … */`) stays opaque and with its statement; a `*/` inside a string in an executable comment does not end it,
  while a plain `/* … */` comment ends at the first `*/`.
- A file that uses `DELIMITER` may have at most 100,000 statements and `DELIMITER` commands together, besides the
  file size limit above.
- A file without the command keeps the behaviour described under Limits below: a compound statement goes whole to the server.
- A malformed command, a string, quoted name or comment that is never closed, or too many statements refuses the
  file before anything runs, with `MigrationFailedException` (`was NOT started`), no failed row, and the line in the
  message (`line n`).
- The checksum still covers the whole file, `DELIMITER` lines included.

Limits:

- A file that creates a stored program (`CREATE [DEFINER=…] PROCEDURE`, `FUNCTION`, `TRIGGER`, `EVENT` or, on
  MariaDB, `PACKAGE`), alters an event (`ALTER EVENT`) or is a MariaDB compound statement (`BEGIN NOT ATOMIC … END`,
  `IF`, `CASE`, `LOOP`, `WHILE`, `REPEAT` or `FOR`, with or without a label) is not split, because its body holds
  semicolons, and goes to the server as one text, unless the file uses `DELIMITER` (see above). The line of a failure
  in such a file can point at a statement inside the body. A file with only that one statement
  needs nothing more; a file that has other statements as well needs `allowMultiQueries=true` in the JDBC URL, or
  the stored program in a file of its own, or `DELIMITER`.
- A server running with `NO_BACKSLASH_ESCAPES` reads a backslash in a string as an ordinary character, the splitter as
  an escape, and under `ANSI_QUOTES` `"…"` is a name, not a string. A file with a backslash before a quote, or with a
  semicolon inside `"…"`, may be split wrongly in these modes; `allowMultiQueries` does not change that.
- An executable comment that holds a whole statement with a semicolon inside is not split further.

### PostgreSQL

PostgreSQL runs a migration in a transaction, so a statement that cannot run inside a transaction block, such as
`CREATE INDEX CONCURRENTLY` or `VACUUM`, fails the migration with `MigrationFailedException`. Nothing is recorded and
nothing is created. To run such a statement, opt the migration out of the transaction, with the statement alone in its
file; see [Running a migration outside a transaction](#running-a-migration-outside-a-transaction). A
`CREATE INDEX CONCURRENTLY` that fails can leave an `INVALID` index behind; see
[Troubleshooting](troubleshooting.md#a-failed-create-index-concurrently-on-postgresql).

[Documentation index](README.md)
