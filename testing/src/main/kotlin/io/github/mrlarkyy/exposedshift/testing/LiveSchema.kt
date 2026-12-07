package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.vendors.MysqlDialect
import org.jetbrains.exposed.v1.core.vendors.SQLiteDialect
import org.jetbrains.exposed.v1.core.vendors.currentDialect
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import java.sql.Connection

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
