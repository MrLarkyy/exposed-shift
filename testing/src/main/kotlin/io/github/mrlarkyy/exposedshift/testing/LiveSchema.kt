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
        "^alter\\s+table\\s+(?:if\\s+exists\\s+)?([\\w.]+)\\s+drop\\s+column\\s+(?:if\\s+exists\\s+)?(\\w+)\\s*;?$",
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
                val qualified = table.nameInDatabaseCase().filterNot { it == '"' || it == '`' }
                val schema = qualified.substringBeforeLast('.', "")
                val name = qualified.substringAfterLast('.')
                if (schema.isEmpty() || schema.equals(current, ignoreCase = true)) {
                    identifierKey(qualified) in currentKeys
                } else {
                    val names =
                        loaded.getOrPut(schema) {
                            val escape = metadata.searchStringEscape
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
     * does not read the columns of `aXb`. On MySQL and MariaDB a backtick-quoted table name is refused, because
     * Exposed cannot read it either.
     *
     * A table that exists without columns (PostgreSQL and H2) is read as an empty list.
     *
     * @throws IllegalStateException if a table is not in the database under that name, or its name is quoted with
     * backticks on MySQL or MariaDB.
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
        val currentScope = (if (catalogIsSchema) connection.catalog else connection.schema).orEmpty()
        val result = LinkedHashMap<Table, List<String>>()
        for (table in tables) {
            val declared = table.nameInDatabaseCase()
            check(!(catalogIsSchema && '`' in declared)) {
                "Exposed cannot read the live columns of the table ${declared.quotedForMessage()}, " +
                    "whose name is quoted with backticks; declare it without backticks"
            }
            val qualified = declared.filterNot { it == '"' }
            val scope = qualified.substringBeforeLast('.', "").ifEmpty { currentScope }
            val name = qualified.substringAfterLast('.')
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
     * Whether [statement] is `ALTER TABLE t DROP COLUMN c` for a table of [live] and a column that [live] does not
     * list: Exposed wants it only because it read the columns of a look-alike table. A quoted or other statement is
     * not matched.
     */
    fun dropsAbsentColumn(
        statement: String,
        live: Map<Table, List<String>>,
    ): Boolean {
        val match = DROP_COLUMN.find(statement.trim()) ?: return false
        val table = identifierKey(match.groupValues[1])
        val columns = live.entries.firstOrNull { identifierKey(it.key.nameInDatabaseCase()) == table }?.value ?: return false
        return columns.none { it.equals(match.groupValues[2], ignoreCase = true) }
    }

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
