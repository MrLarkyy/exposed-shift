plugins {
    id("shift.kotlin-library")
    alias(libs.plugins.jmh)
}

description = "Exposed-independent model and rules of exposed-shift: migrations, checksums and the SQL resource loader."

jmh {
    jmhVersion = libs.versions.jmh.asProvider()
    resultFormat = "JSON"
    resultsFile = layout.buildDirectory.file("reports/jmh/results.json")
    humanOutputFile = layout.buildDirectory.file("reports/jmh/human.txt")
    profilers = listOf("gc")
    providers.gradleProperty("jmhIncludes").orNull?.let { includes = listOf(it) }
    fork = 1
    warmupIterations = 3
    warmup = "1s"
    iterations = 5
    timeOnIteration = "1s"
}
