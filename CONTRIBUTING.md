# Contributing

Thank you for your interest in exposed-shift.

## Requirements

- JDK 17 or newer (the build uses a Java 17 toolchain)
- Kotlin 2.3 or newer is the supported language level for consumers

## Build and test

```bash
./gradlew build            # compile, ktlint, API check, tests against the lowest Exposed
./gradlew testCurrent      # tests against the current Exposed release
./gradlew testNewest       # tests against the newest verified Exposed release
./gradlew integrationTest  # tests tagged "integration" against the lowest Exposed
./gradlew integrationTestCurrent integrationTestNewest  # the same against the current and newest Exposed
```

CI runs every test task on JVM 17 and 21; the integration tasks run in their own job.

Integration tests for PostgreSQL, MySQL and MariaDB start containers and need a running Docker daemon.
SQLite and H2 run in process. Without Docker the container tests are skipped locally with a message.
When Docker is available the container tests always run. Pass `-PrequireDocker=true` to fail instead of
skipping when Docker is missing (the default when the `CI` environment variable is `true`), or
`-PrequireDocker=false` to skip when it is missing even on CI. In the `exposed` module a guard fails an
integration task that ran no tests and logs a warning with the skip reason when tests were skipped.
The database images use major-version tags that move over time; they serve the tests only and are not a
statement of supported database versions.

The build compiles with a Java 17 toolchain; pass `-PtestJdk=21` to run the tests on another JDK.

## Guidelines

- Kotlin only. The build enables explicit API mode; everything that is not public API is `internal`.
- Use only the public API of Exposed that every supported version has. Code compiles against the
  lowest supported Exposed version.
- The public API is guarded by binary compatibility validation. Run `./gradlew apiDump` only for a
  deliberate API change and commit the changed `.api` files. A breaking change needs a CHANGELOG entry.
- Format with ktlint (`./gradlew ktlintFormat`); `ktlintCheck` runs as part of `build`.
- Versions live in `gradle/libs.versions.toml`. The supported versions table in the README must match it;
  `checkReadmeVersions` parses the rows under "Supported versions" (Exposed versions and their
  lowest/current/newest roles, the Kotlin and JVM requirements) and fails on any difference, including stale rows.
- ktlint also checks the root build scripts and `build-logic` (`ktlintCheck`).
- Behaviour tests run against real databases per dialect.
- Commit subjects are short, lowercase and imperative.
