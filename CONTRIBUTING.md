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
./gradlew integrationTest  # tests tagged "integration"
```

## Guidelines

- Kotlin only. The build enables explicit API mode; everything that is not public API is `internal`.
- Use only the public API of Exposed that every supported version has. Code compiles against the
  lowest supported Exposed version.
- The public API is guarded by binary compatibility validation. Run `./gradlew apiDump` only for a
  deliberate API change and commit the changed `.api` files. A breaking change needs a CHANGELOG entry.
- Format with ktlint (`./gradlew ktlintFormat`); `ktlintCheck` runs as part of `build`.
- Versions live in `gradle/libs.versions.toml`. The supported versions table in the README must match it;
  `checkReadmeVersions` verifies this.
- Behaviour tests run against real databases per dialect.
- Commit subjects are short, lowercase and imperative.
