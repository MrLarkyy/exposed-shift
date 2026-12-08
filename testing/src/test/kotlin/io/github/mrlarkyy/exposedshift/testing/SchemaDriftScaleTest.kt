package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Tag
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DatabaseMetaData
import java.sql.DriverManager
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class SchemaDriftScaleTest {
    private fun wide(
        name: String,
        columns: Int,
    ): Table =
        object : Table(name) {
            init {
                repeat(columns) { integer("c$it") }
            }
        }

    private fun <T : Any> delegating(
        type: Class<T>,
        target: T,
        onCall: (String) -> Unit,
        wrap: (Any?) -> Any?,
    ): T {
        val handler =
            java.lang.reflect.InvocationHandler { _, method, args ->
                onCall(method.name)
                try {
                    wrap(method.invoke(target, *(args ?: emptyArray())))
                } catch (failure: InvocationTargetException) {
                    throw failure.targetException
                }
            }
        return type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type), handler))
    }

    private fun countingDatabase(mixedCaseReads: AtomicInteger): Database {
        val url = "jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1"
        return Database.connect(getNewConnection = {
            val connection = DriverManager.getConnection(url)
            val countRead = { call: String ->
                if (call == "supportsMixedCaseQuotedIdentifiers") mixedCaseReads.incrementAndGet()
            }
            delegating(Connection::class.java, connection, {}) { result ->
                if (result is DatabaseMetaData) {
                    delegating(DatabaseMetaData::class.java, result, countRead) { it }
                } else {
                    result
                }
            }
        })
    }

    private fun mixedCaseReadsOfCompare(columns: Int): Int {
        val reads = AtomicInteger()
        val database = countingDatabase(reads)
        val table = wide("wide_$columns", columns)
        transaction(database) { SchemaUtils.create(table) }
        reads.set(0)
        SchemaDrift.compare(database, listOf(table)).assertNoDrift()
        return reads.get()
    }

    @Test
    fun `reads the quoted identifier flag once however many columns are compared`() {
        val small = mixedCaseReadsOfCompare(5)
        val large = mixedCaseReadsOfCompare(300)
        assertTrue(small > 0, "the flag was never read: the count proves nothing")
        assertEquals(small, large, "the flag is read per column")
    }

    @Test
    @Tag("benchmark")
    fun `compares a table of 400 columns within budget`() {
        val database = DriftSupport.newH2()
        val table = wide("wide_400", 400)
        transaction(database) { SchemaUtils.create(table) }
        SchemaDrift.compare(database, listOf(table)).assertNoDrift()
        val took = measureTime { SchemaDrift.compare(database, listOf(table)).assertNoDrift() }
        assertTrue(took < 5.seconds, "took $took")
    }
}
