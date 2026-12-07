package sample

import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.Shift
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.system.exitProcess
import kotlin.time.measureTimedValue

private const val FIRST_MIGRATION = "db/migration/V1__create_greeting.sql"

/**
 * Applies the migrations found in this executable jar to the database at the JDBC URL in the first argument
 * and prints what happened, one `key=value` line each.
 */
fun main(args: Array<String>) {
    val url = args.singleOrNull()
    if (url == null) {
        System.err.println("usage: <jdbc url>")
        exitProcess(2)
    }
    try {
        val loader = Thread.currentThread().contextClassLoader
        println("loader=${loader.javaClass.name}")
        val database = Database.connect(url)
        val (registry, loadTime) = measureTimedValue { MigrationRegistry.build { sql("db/migration") } }
        println("loadMillis=${loadTime.inWholeMilliseconds}")
        val result = Shift.configure(database, registry).migrate()
        println("applied=${result.applied.joinToString(",") { it.version.toString() }}")
        registry.migrationSet.migrations.forEach { println("checksum.${it.version}=${it.checksum}") }
        val stream = loader.getResourceAsStream(FIRST_MIGRATION) ?: error("resource $FIRST_MIGRATION is gone after loading")
        stream.use { it.readBytes() }
        println("afterClose=ok")
    } catch (e: Exception) {
        System.err.println("failed: ${e.message}")
        exitProcess(1)
    }
}
