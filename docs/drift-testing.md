# Drift testing

The `testing` module (`exposed-shift-testing`) checks that the migrations build the schema your Exposed tables
describe. `SchemaDrift.check` migrates an empty database with the real runner and compares the result with the tables
you pass:

```kotlin
val registry = MigrationRegistry.build { sql("db/migration") }
SchemaDrift.check(database, registry, listOf(Users, Items)).assertNoDrift()
```

The report lists missing and unexpected tables and columns, and the statements Exposed would still need to make the
database match. `assertNoDrift()` throws a plain `AssertionError` with that report, so any test framework shows it as
a failed test. The history table (`schema_history`, or the `historyTable` you set) is never reported. Pass a block to
ignore more: `ignoreTables("audit_log")`, `ignoreColumns("items.legacy_note")` (written `table.column`),
`ignoreColumnTypes("items.payload")` (SQLite and PostgreSQL, hides just the type comparison of a column) and
`historyTable = "..."`. Table and column names match case-insensitively and without a schema; `historyTable` follows
the rule of `Shift.configure` (lower case `[a-z_][a-z0-9_]*`, at most 48 characters), and may be schema-qualified
such as `audit.schema_history`; it is matched by its table part. An invalid value throws `IllegalArgumentException`.
A name with a schema in `ignoreTables`, such as `public.items`, throws it too. So does an entry that matches
nothing, and the message names every such entry, so a misspelt, renamed or dropped name does not hide drift
unnoticed. An `ignoreTables` entry must be a table you declare or a table of the database, `ignoreColumns` a
declared column or a column the database has in a compared table, and `ignoreColumnTypes` a declared column. A
quoted name matches without its quotes; a column name keeps its dots, so `ignoreColumns("items.x.b")` ignores the
column `x.b`, which is not the column `b`. Ignoring a column also leaves out the statements
that add, change or drop it and the indexes on it; foreign keys that reference it are still reported. On H2 the index
it creates for each foreign key is not reported as an index to drop.

Exception to the case rule: on PostgreSQL and H2 the database keeps the case of a name, so the drift check compares a
column by exactly the name Exposed writes into its SQL. Exposed quotes some column names, such as a mixed-case
`firstName` or a keyword such as `name` (in lower case), and the database keeps those as written; every other name
is written unquoted and stored folded, `firstname` on PostgreSQL and `FIRSTNAME` on H2 (`firstname` on H2 with
`DATABASE_TO_LOWER=TRUE`). A live column in another case
is one every query of Exposed fails on: a migration that creates `firstName` unquoted gets `firstname` or
`FIRSTNAME`, and one that writes `"FirstName"` for a declared `firstname` keeps the capitals. Such a column is reported
as unexpected and the declared one as missing, under the name Exposed writes. Write the name in the migration the way
Exposed does (`"firstName"` quoted, `firstname` unquoted); `ignoreColumns("notes.name")` hides the report if the
difference is intended. Two live columns whose names differ only in case, such as `firstname` and `"FirstName"`, are
two columns: the one with the exact name is the declared column and the other one is reported as unexpected, whichever
was created first. MySQL, MariaDB and SQLite match column names without regard to case, and so does H2 opened with
`CASE_INSENSITIVE_IDENTIFIERS=TRUE`, where the database resolves a name in any case and no case difference is drift.

A table that exists without any columns (PostgreSQL and H2 allow it) is reported with every declared column missing,
and no statements are listed for it. A declared table that the database has on PostgreSQL and H2 only under a name in
another case (`"Items"` for a declared `items`) fails with an error that names it as declared. Exposed reads a table declared
unquoted with a mixed-case name (`Table("Items")`) as `items` or `ITEMS`, so declare such a table quoted
(`Table("\"Items\"")`) when the database keeps it as `Items`.

Known limit: on MySQL and MariaDB a column declared with backticks in its name (``varchar("`Title`")``) is not
reported, but Exposed itself still proposes to add and drop it for a correct schema, so `statements` lists those two
statements; hide them with `ignoreColumns`.

`check` refuses a database that already has tables other than the history table and the ignored ones, so use a new
in-memory or container database for each call. It also refuses a database in which one of the declared tables already
exists in another schema (another database on MySQL and MariaDB, an attached database on SQLite). Use a new
database or schema first. `ignoreTables` also lets such a table pass, but an ignored table is not compared at all, and
an entry matches by name only, so it also hides a live table of that name in the current schema.
`SchemaDrift.compare(database, tables)` only compares a database that is already migrated and does not change it.

## What is tested

On every dialect, `check` refuses a database in which a declared table already exists in another schema.
`check` and `compare` both work on SQLite. On PostgreSQL, MySQL and MariaDB, at the oldest and the newest version of
the [Supported versions](../README.md#supported-versions) table, a migrated database that matches the tables is
reported clean, and a missing table, column, unique index or foreign key is reported. A column whose default value
differs from the table (`qty INT DEFAULT 1` in the migration, `.default(0)` in the table) is reported, with the column
in the statements, on H2, PostgreSQL, MySQL and MariaDB. On SQLite Exposed does not report a changed default, so the
drift check compares the defaults itself and lists them as `Changed column defaults`, with the table and column and
both values. They are also listed in `SchemaDriftReport.changedDefaults`, and `isClean` is false for them while
`missingColumns`, `statements` and the other lists can all be empty. Defaults that mean the same are not reported:
`'x'` and `"x"`, `0` and `0.0` or `(0)` (in a text column `0` and `0.0` differ, as SQLite stores different text), `1` and `TRUE`, `0x10` and `16`, `current_timestamp` and
`CURRENT_TIMESTAMP`, and plain decimal text such as `'0'` in a numeric column. Numbers and text follow SQLite: `'0x10'`
stays text in a numeric column, and a text column holds `1.5` for `1.50`, `16` for `0x10` and `100.0` for `1e2`. Where
the rendering cannot be reproduced the default is reported.
An expression is compared token by token, ignoring spaces and the case of words, so `1+1` is not equal to `2`;
`ignoreColumns("table.column")` hides the line for a column. A default that exists only in the database or only in
the table is reported too. On H2 the lock table of the migration lock (`<history table>_lock`, see
[Locking](locking-and-dirty-state.md#locking)) is ignored like the history table when it is found only in the
database; a table of yours with that name is still compared.

On SQLite the drift check also compares the type and the nullability of each column, because Exposed does not report
them there. A changed type is listed under `Changed column types` and in `SchemaDriftReport.changedTypes`, a changed
nullability under `Changed column nullability` and in `changedNullability`; each line names the table and column with
the database value and the tables value, and `isClean` is false for them. The lists are empty on other databases.
Types are compared by their SQLite affinity (the rule SQLite applies to the declared type name), not by spelling:
`INT`, `INTEGER`, `BIGINT`, `NUMERIC`, `BOOLEAN` and `DECIMAL` are interchangeable (SQLite stores them the same way;
`bool()` may be migrated as `INTEGER`), `VARCHAR(50)`, `TEXT` and `CLOB` are equal, but `TEXT` in the migration for an
`integer` column is reported. Lengths and precision are not compared, so `VARCHAR(20)` for `varchar(50)` is clean.
These common spellings are reported, because Exposed writes another affinity:

- `float` is written as `SINGLE` (numeric), so `REAL` or `FLOAT` in the migration is reported.
- `binary(n)` is written as `VARBINARY(n)` and `uuid` as `BINARY(16)` (both numeric), so `BLOB` is reported.
- `date`, `datetime`, `timestamp` and `timestampWithTimeZone` columns are written as `TEXT`, so `DATE`, `DATETIME` or
  `TIMESTAMP` in the migration is reported; write `TEXT`.
- `time` columns are written as `TIME` (numeric), so `TEXT` in the migration is reported; write `TIME`.

An auto increment key must be a real rowid alias in the migration: the single primary key column of type exactly
`INTEGER` (`INTEGER PRIMARY KEY`, with or without `AUTOINCREMENT`). `BIGINT PRIMARY KEY` or `INTEGER PRIMARY KEY DESC`
is reported as a changed type, because that key is not an auto incrementing rowid alias, so an insert without an id
gets no generated id there; `INT` and `BIGINT` are not accepted for such a key. That line has its own shape:
`"table.column": database "BIGINT" is not an INTEGER PRIMARY KEY rowid alias, tables "<type>" is auto incremented`,
where the quoted values are the declared types of the database and of the tables. A column declared `INTEGER PRIMARY KEY` in the migration counts as NOT NULL even though SQLite reports
it as nullable; any other primary key column that lacks `NOT NULL` in the migration is reported when the table
declares it NOT NULL. `ignoreColumns("table.column")` hides the default, type and nullability lines of that column.
`ignoreColumnTypes("table.column")` hides only the type line, the rowid alias line above included (so it can hide a key
that generates no id); the default and nullability lines, and a missing or unexpected column, are still reported. It
has no effect on other databases than SQLite and PostgreSQL (below), and `ignoreColumns` on the same column wins.

On PostgreSQL `ignoreColumnTypes("table.column")` removes the `ALTER COLUMN ... TYPE ...` part from the statement for
that column, so a changed type, length or precision is no longer reported; a change of nullability or default of
the same column stays in the statement, and a statement that has nothing left is dropped. On MySQL, MariaDB and H2 it has no
effect: Exposed writes one `MODIFY COLUMN` or `ALTER COLUMN` that restates the type, default and nullability of the
column whatever changed, and the drift check does not compare them itself. Use `ignoreColumns` there.

## Dependencies

The `testing` module declares `exposed-migration-jdbc` at the lowest supported Exposed version. That version is a
minimum, not a pin: Gradle resolves the highest version found in your dependency graph, so with your other Exposed
artifacts at a newer version, `exposed-migration-jdbc` follows them once you declare it yourself next to them
(`testImplementation("org.jetbrains.exposed:exposed-migration-jdbc:<your Exposed version>")`). Maven takes the declared
version as a soft requirement, so declare `exposed-migration-jdbc` with the same version as your other Exposed
artifacts there. Mixing Exposed artifacts of different versions is not supported by Exposed itself.

## Table names and schemas

- A declared table in another schema (for example `Table("audit.log")`) is looked up in that schema. If it is not
  there it is reported as a missing table. Undeclared tables of that schema are not listed as unexpected: only the
  current schema is scanned for those. `check` refuses a database in which a declared table already exists in that
  schema, unless the table is ignored.
- On SQLite another schema is a database attached to the connection (`Table("attached.items")`). `ATTACH` is per
  connection, so attach it on every connection, for example in `setupConnection`; a table of a database that is not
  attached, or that the attached database lacks, is reported as missing. A declared attached table is compared with its
  own columns, never with a table of the same name in `main`. Exposed reads only `main` and `temp`, so no statements
  (indexes, foreign keys) are listed for an attached table.

  ```kotlin
  val database =
      Database.connect(
          "jdbc:sqlite:main.db",
          driver = "org.sqlite.JDBC",
          setupConnection = { connection ->
              connection.createStatement().use { it.execute("ATTACH DATABASE 'attached.db' AS attached") }
          },
      )
  ```

  Ignore entries name a table without its schema, so `ignoreColumns("items.note")` applies to the table `items` of
  `main` and of every attached database alike.
- The live columns of each declared table are read by its exact name. A name that contains `_` or `%` (`a_b`) is not
  matched against a look-alike table (`aXb`). On PostgreSQL, H2, MySQL and MariaDB the case of the name follows the
  database: exact where quoted identifiers keep their case, otherwise ignored.
- Exposed generates its own statements from a name pattern, so for a look-alike table it can still propose
  `ALTER TABLE ... DROP COLUMN` for a column of the other table. The drift check drops only those statements, and
  only when the column is not a live column of the declared table. All other statements are reported unchanged.
- A dot inside quotes is part of the name: `Table("\"my.table\"")` is the table `my.table` in the current schema,
  not the table `table` in the schema `my`. It is compared by its columns on PostgreSQL, H2 and SQLite, and with
  backticks on MySQL and MariaDB. Name it in the ignore options with the quotes: `ignoreTables("\"my.table\"")` and
  `ignoreColumns("\"my.table\".note")`. `ignoreTables("my.table")` is refused, because an unquoted dot separates a
  schema from a table, and ignoring a table of another schema is not supported. A live table `table` and a live
  table `my.table` do not hide each other.
- On MySQL and MariaDB a declared table name wrapped in backticks is compared by its live columns, so missing and
  unexpected columns and a missing table are reported. Exposed cannot read such a table, so `statements` and the column
  changes of MySQL and MariaDB do not list it.

[Documentation index](README.md)
