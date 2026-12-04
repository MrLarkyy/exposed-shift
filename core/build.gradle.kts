plugins {
    id("shift.kotlin-library")
    alias(libs.plugins.jmh)
}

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
