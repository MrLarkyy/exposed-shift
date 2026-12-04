package io.github.mrlarkyy.exposedshift.exposed.history

private const val CREATE_TABLE_PREFIX = "CREATE TABLE"

/**
 * Appends [options] to the first statement of [statements], the `CREATE TABLE` of the history table; the other
 * statements are kept as they are.
 *
 * @throws IllegalStateException if the first statement is missing, is not a `CREATE TABLE` or does not end with `)`;
 * the message never contains the SQL text.
 */
internal fun withTableOptions(
    statements: List<String>,
    options: String,
): List<String> {
    val first = statements.firstOrNull()?.trimEnd()
    check(first != null && first.startsWith(CREATE_TABLE_PREFIX, ignoreCase = true) && first.endsWith(")")) {
        "The history table DDL has an unexpected shape; cannot apply the table options"
    }
    return listOf("$first $options") + statements.drop(1)
}
