package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.vendors.H2Dialect
import org.jetbrains.exposed.v1.core.vendors.MysqlDialect
import org.jetbrains.exposed.v1.core.vendors.PostgreSQLDialect
import org.jetbrains.exposed.v1.core.vendors.SQLiteDialect
import org.jetbrains.exposed.v1.core.vendors.currentDialect
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import java.sql.Connection
import java.sql.DatabaseMetaData

private val DROP_COLUMN =
    Regex(
        "^alter\\s+table\\s+(?:if\\s+exists\\s+)?($STATEMENT_NAME)\\s+drop\\s+column\\s+(?:if\\s+exists\\s+)?" +
            "($STATEMENT_NAME)\\s*;?$",
        RegexOption.IGNORE_CASE,
    )

/**
 * Reads the live database through plain JDBC metadata where Exposed reads only the current schema or reads names as
 * patterns. Must run inside a transaction.
 */
internal object LiveSchema {
    /**
     * Splits [declared] into the tables the database has and the tables it lacks. A table without a schema, or in the
     * current one, is present when its key is in [currentKeys]; a table in another schema is looked up in that schema,
     * with one metadata call per distinct schema. SQLite keeps the current-schema rule.
     */
    fun partition(
        declared: List<Table>,
        currentKeys: Set<String>,
    ): Pair<List<Table>, List<Table>> {
        val dialect = currentDialect
        val connection = TransactionManager.current().connection.connection as Connection
        val catalogIsSchema = dialect is MysqlDialect
        val current = (if (catalogIsSchema) connection.catalog else connection.schema).orEmpty()
        val metadata = connection.metaData
        val mixedCase = metadata.supportsMixedCaseQuotedIdentifiers()
        val loaded = HashMap<String, Set<String>>()
        return if (dialect is SQLiteDialect) {
            declared.partition { identifierKey(it.nameInDatabaseCase()) in currentKeys }
        } else {
            declared.partition { table ->
                val parsed = TableName.parse(table.nameInDatabaseCase())
                val schema = parsed.schema.orEmpty()
                val name = parsed.name
                if (schema.isEmpty() || schema.equals(current, ignoreCase = true)) {
                    identifierKey(table.nameInDatabaseCase()) in currentKeys
                } else {
                    val names =
                        loaded.getOrPut(schema) {
                            val escape = metadata.searchStringEscape.orEmpty()
                            val found = HashSet<String>()
                            val rows =
                                if (catalogIsSchema) {
                                    metadata.getTables(schema, null, "%", null)
                                } else {
                                    metadata.getTables(null, escapePattern(schema, escape), "%", null)
                                }
                            rows.use {
                                while (it.next()) {
                                    val row = it.getString("TABLE_NAME")
                                    found.add(if (mixedCase) row else row.lowercase())
                                }
                            }
                            found
                        }
                    (if (mixedCase) name else name.lowercase()) in names
                }
            }
        }
    }

    /**
     * The live column names of each of [tables], read by the exact table name: a name is never a pattern, so `a_b`
     * does not read the columns of `aXb`. Backticks around a name are dropped.
     *
     * A table that exists without columns (PostgreSQL and H2) is read as an empty list.
     *
     * @throws IllegalStateException if a table is not in the database under that name.
     */
    fun columns(tables: List<Table>): Map<Table, List<String>> {
        if (tables.isEmpty()) return emptyMap()
        val dialect = currentDialect
        val connection = TransactionManager.current().connection.connection as Connection
        val catalogIsSchema = dialect is MysqlDialect
        val sqlite = dialect is SQLiteDialect
        val keepsCase = dialect is PostgreSQLDialect || dialect is H2Dialect
        val metadata = connection.metaData
        val mixedCase = metadata.supportsMixedCaseQuotedIdentifiers()
        val escape = metadata.searchStringEscape.orEmpty()
        val currentScope = currentScope()
        val result = LinkedHashMap<Table, List<String>>()
        for (table in tables) {
            val parsed = TableName.parse(table.nameInDatabaseCase())
            val scope = parsed.schema.orEmpty().ifEmpty { currentScope }
            val name = parsed.name
            val rows =
                when {
                    sqlite -> metadata.getColumns(null, null, name, "%")
                    catalogIsSchema -> metadata.getColumns(scope, null, escapePattern(name, escape), "%")
                    else -> metadata.getColumns(null, escapePattern(scope, escape), escapePattern(name, escape), "%")
                }
            val found = ArrayList<String>()
            rows.use {
                while (it.next()) {
                    val rowScope = if (sqlite) null else it.getString(if (catalogIsSchema) "TABLE_CAT" else "TABLE_SCHEM")
                    val sameTable = sameName(it.getString("TABLE_NAME"), name, mixedCase || keepsCase)
                    val sameScope = rowScope == null || sameName(rowScope, scope, mixedCase)
                    if (sameTable && sameScope) found.add(it.getString("COLUMN_NAME"))
                }
            }
            // Only PostgreSQL and H2 allow a table without columns: it exists, and has none live.
            val empty = found.isEmpty() && keepsCase && hasTable(metadata, connection.catalog, scope, name, escape)
            check(found.isNotEmpty() || empty) {
                "The database has no table that matches the declared table ${table.tableName.quotedForMessage()}; " +
                    "check the schema and the case of the name"
            }
            result[table] = found
        }
        return result
    }

    private fun hasTable(
        metadata: DatabaseMetaData,
        catalog: String?,
        scope: String,
        name: String,
        escape: String,
    ): Boolean {
        val schemaPattern = scope.takeIf { it.isNotEmpty() }?.let { escapePattern(it, escape) }
        metadata.getTables(catalog, schemaPattern, escapePattern(name, escape), null).use { rows ->
            while (rows.next()) {
                if (rows.getString("TABLE_NAME") == name) return true
            }
        }
        return false
    }

    /**
     * The keys of the [declared] tables that live in the current schema: a table without a schema, or in the current
     * one. A table of another schema must not hide a live table of the same name here. SQLite has one scope.
     */
    fun currentScopeKeys(declared: List<Table>): Set<String> {
        val dialect = currentDialect
        val current = currentScope()
        return declared
            .filter { table ->
                val schema = TableName.parse(table.nameInDatabaseCase()).schema.orEmpty()
                dialect is SQLiteDialect || schema.isEmpty() || schema.equals(current, ignoreCase = true)
            }.mapTo(HashSet()) { identifierKey(it.nameInDatabaseCase()) }
    }

    /**
     * The name of the current schema (the current database on MySQL and MariaDB), empty when the connection has none.
     * Must run inside a transaction.
     */
    fun currentScope(): String {
        val connection = TransactionManager.current().connection.connection as Connection
        return (if (currentDialect is MysqlDialect) connection.catalog else connection.schema).orEmpty()
    }

    /**
     * Whether Exposed cannot read [table] from the database: on MySQL and MariaDB its name is wrapped in backticks.
     * Must run inside a transaction.
     */
    fun unreadableByExposed(table: Table): Boolean = currentDialect is MysqlDialect && '`' in table.nameInDatabaseCase()

    /**
     * Whether [statement] is `ALTER TABLE t DROP COLUMN c` for a table of [live], matched by schema and name,
     * and a column that [live] does not list: Exposed wants it only because it read the columns of a look-alike
     * table. The table and column may be quoted; a dot inside quotes belongs to the name. Another statement is not
     * matched.
     */
    fun dropsAbsentColumn(
        statement: String,
        live: Map<Table, List<String>>,
    ): Boolean {
        val match = DROP_COLUMN.find(statement.trim()) ?: return false
        val table = folded(TableName.parse(match.groupValues[1]))
        val column = TableName.parse(match.groupValues[2].removeSuffix(";")).name
        val columns =
            live.entries.firstOrNull { folded(TableName.parse(it.key.nameInDatabaseCase())) == table }?.value
                ?: return false
        return columns.none { it.equals(column, ignoreCase = true) }
    }

    private fun folded(name: TableName): TableName = TableName(name.schema?.lowercase(), name.name.lowercase())

    private fun sameName(
        row: String,
        declared: String,
        mixedCase: Boolean,
    ): Boolean = if (mixedCase) row == declared else row.equals(declared, ignoreCase = true)

    private fun escapePattern(
        value: String,
        escape: String,
    ): String =
        buildString {
            for (c in value) {
                if (c == '_' || c == '%' || (escape.isNotEmpty() && c == escape[0])) append(escape)
                append(c)
            }
        }
}
