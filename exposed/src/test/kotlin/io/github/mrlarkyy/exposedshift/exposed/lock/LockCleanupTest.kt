package io.github.mrlarkyy.exposedshift.exposed.lock

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Pins what happens to the lock connection on every path of acquire and release, over a scripted connection. */
class LockCleanupTest {
    private val closed = listOf("close")
    private val aborted = listOf("abort", "close")

    private fun postgres(
        tryLock: Answer = Answer.Row(true),
        schema: Answer = Answer.Row("public"),
        unlock: Answer = Answer.Row(true),
        closeFails: Boolean = false,
    ): Pair<ScriptedConnection, MigrationLock> {
        val fake =
            ScriptedConnection(
                mapOf(
                    "current_schema" to schema,
                    "pg_try_advisory_lock" to tryLock,
                    "pg_advisory_unlock" to unlock,
                ),
                closeFails,
            )
        return fake to PostgresAdvisoryLock(fake.database(), HistoryTableName.DEFAULT)
    }

    private fun mysql(
        getLock: Answer = Answer.Row(1),
        database: Answer = Answer.Row("app"),
        release: Answer = Answer.Row(1),
        closeFails: Boolean = false,
    ): Pair<ScriptedConnection, MigrationLock> {
        val fake =
            ScriptedConnection(
                mapOf(
                    "DATABASE()" to database,
                    "GET_LOCK" to getLock,
                    "RELEASE_LOCK" to release,
                ),
                closeFails,
            )
        return fake to MysqlNamedLock("MySQL", fake.database(), HistoryTableName.DEFAULT)
    }

    private fun both(
        postgresCase: Pair<ScriptedConnection, MigrationLock>,
        mysqlCase: Pair<ScriptedConnection, MigrationLock>,
        check: (ScriptedConnection, MigrationLock) -> Unit,
    ) {
        check(postgresCase.first, postgresCase.second)
        check(mysqlCase.first, mysqlCase.second)
    }

    @Test
    fun `a timeout closes the lock connection`() {
        both(postgres(Answer.Row(false)), mysql(Answer.Row(0))) { fake, lock ->
            assertEquals(false, lock.acquire(Duration.ZERO))
            assertEquals(closed, fake.events)
        }
    }

    @Test
    fun `an interrupt while waiting closes the lock connection`() {
        both(postgres(Answer.Row(false)), mysql(Answer.Row(0))) { fake, lock ->
            Thread.currentThread().interrupt()
            try {
                assertFailsWith<InterruptedException> { lock.acquire(5.seconds) }
            } finally {
                Thread.interrupted()
            }
            assertEquals(closed, fake.events)
        }
    }

    @Test
    fun `a failing lock statement closes the lock connection`() {
        both(postgres(Answer.Failure()), mysql(Answer.Failure())) { fake, lock ->
            assertFailsWith<IllegalStateException> { lock.acquire(Duration.ZERO) }
            assertEquals(closed, fake.events)
        }
    }

    @Test
    fun `an unset current schema or database fails and closes the lock connection`() {
        both(postgres(schema = Answer.Row(null)), mysql(database = Answer.Row(null))) { fake, lock ->
            val error = assertFailsWith<IllegalStateException> { lock.acquire(Duration.ZERO) }
            assertTrue("schema_history" in checkNotNull(error.message), error.message)
            assertEquals(closed, fake.events)
        }
    }

    @Test
    fun `GET_LOCK answering NULL or no row fails and closes the lock connection`() {
        for (answer in listOf(Answer.Row(null), Answer.NoRow)) {
            val (fake, lock) = mysql(getLock = answer)
            assertFailsWith<IllegalStateException> { lock.acquire(Duration.ZERO) }
            assertEquals(closed, fake.events)
        }
    }

    @Test
    fun `an unlock that answers false aborts the lock connection`() {
        both(postgres(unlock = Answer.Row(false)), mysql(release = Answer.Row(0))) { fake, lock ->
            assertTrue(lock.acquire(Duration.ZERO))
            assertFailsWith<IllegalStateException> { lock.release() }
            assertEquals(aborted, fake.events)
        }
    }

    @Test
    fun `an unlock that answers NULL or fails aborts the lock connection`() {
        for (answer in listOf(Answer.Row(null), Answer.Failure())) {
            both(postgres(unlock = answer), mysql(release = answer)) { fake, lock ->
                assertTrue(lock.acquire(Duration.ZERO))
                assertFailsWith<IllegalStateException> { lock.release() }
                assertEquals(aborted, fake.events)
            }
        }
    }

    @Test
    fun `a confirmed unlock closes the lock connection once`() {
        both(postgres(), mysql()) { fake, lock ->
            assertTrue(lock.acquire(Duration.ZERO))
            lock.release()
            assertEquals(closed, fake.events)
        }
    }

    @Test
    fun `a close that fails after a confirmed unlock does not fail the release`() {
        both(postgres(closeFails = true), mysql(closeFails = true)) { fake, lock ->
            assertTrue(lock.acquire(Duration.ZERO))
            lock.release()
            assertEquals(closed, fake.events)
        }
    }
}
