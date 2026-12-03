package io.github.mrlarkyy.exposedshift.exposed.testdb

import org.jetbrains.exposed.v1.core.Table

/**
 * Asserts that the Exposed core on the classpath is the version of the running test lane, read from the system
 * property `exposedShift.expectedExposedVersion`.
 */
public fun assertExposedCoreVersion() {
    val expected =
        checkNotNull(System.getProperty("exposedShift.expectedExposedVersion")) {
            "System property exposedShift.expectedExposedVersion is not set"
        }
    val location = Table::class.java.protectionDomain.codeSource.location
    val jar = location.path.substringAfterLast('/')
    check(jar == "exposed-core-$expected.jar") {
        "Expected exposed-core-$expected.jar on the classpath but found $jar"
    }
}
