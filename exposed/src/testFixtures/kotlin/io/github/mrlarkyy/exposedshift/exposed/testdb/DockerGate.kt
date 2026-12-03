package io.github.mrlarkyy.exposedshift.exposed.testdb

import org.junit.jupiter.api.Assumptions
import org.testcontainers.DockerClientFactory

/**
 * Decides whether a test that needs Docker runs, is skipped or fails.
 *
 * Docker is required when the system property `exposedShift.requireDocker` is `true`, or, if it is not set,
 * when the environment variable `CI` is `true`.
 */
public object DockerGate {
    /** The outcome of the gate. */
    public enum class Decision { RUN, SKIP, FAIL }

    private const val REQUIRE_PROPERTY = "exposedShift.requireDocker"

    private const val ATTEMPTS = 3
    private const val RETRY_DELAY_MILLIS = 1_000L

    private val available: Boolean by lazy {
        probe(ATTEMPTS, RETRY_DELAY_MILLIS) {
            runCatching { DockerClientFactory.instance().isDockerAvailable }.getOrDefault(false)
        }
    }

    /**
     * Runs [check] up to [attempts] times, sleeping [delayMillis] between attempts, and returns `true` as soon as
     * it does. Docker can report itself unavailable for a moment while other processes use it, so only an
     * unavailable answer is retried.
     */
    public fun probe(
        attempts: Int,
        delayMillis: Long,
        check: () -> Boolean,
    ): Boolean {
        require(attempts > 0) { "attempts must be positive but was $attempts" }
        repeat(attempts) { attempt ->
            if (check()) return true
            if (attempt < attempts - 1) Thread.sleep(delayMillis)
        }
        return false
    }

    /** Returns what to do for the given Docker availability and requirement. */
    public fun decide(
        available: Boolean,
        required: Boolean,
    ): Decision =
        when {
            available -> Decision.RUN
            required -> Decision.FAIL
            else -> Decision.SKIP
        }

    /**
     * Gates a test on [database]: returns when it can run, skips the test through an assumption when Docker is
     * missing and optional, and throws [IllegalStateException] when Docker is missing and required.
     */
    public fun check(database: TestDatabase) {
        if (!database.needsDocker) return
        when (decide(available, isRequired())) {
            Decision.RUN -> Unit
            Decision.SKIP -> skip(database)
            Decision.FAIL -> fail(database)
        }
    }

    private fun skip(database: TestDatabase) {
        Assumptions.assumeTrue(
            false,
            "Docker is not available; skipping the $database integration test. " +
                "Start Docker to run it; CI or -PrequireDocker=true make this a failure.",
        )
    }

    private fun fail(database: TestDatabase): Nothing =
        throw IllegalStateException(
            "Docker is required (CI or -PrequireDocker=true) but not available; cannot start $database.",
        )

    /** Returns whether Docker is required: the system [property] wins over the `CI` environment value [ci]. */
    public fun required(
        property: String?,
        ci: String?,
    ): Boolean = (property ?: ci) == "true"

    private fun isRequired(): Boolean = required(System.getProperty(REQUIRE_PROPERTY), System.getenv("CI"))
}
