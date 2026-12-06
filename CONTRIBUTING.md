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
./gradlew testEmbeddedLowest  # unit tests against the oldest declared H2 and sqlite-jdbc drivers
./gradlew integrationTest  # tests tagged "integration" against the lowest Exposed
./gradlew integrationTestCurrent integrationTestNewest  # the same against the current and newest Exposed
```

CI runs every test task on JVM 17 and 21; the integration tasks run in their own job.

Integration tests for PostgreSQL, MySQL and MariaDB start containers and need a running Docker daemon.
SQLite and H2 run in process. Without Docker the container tests are skipped locally with a message.
When Docker is available the container tests always run. Pass `-PrequireDocker=true` to fail instead of
skipping when Docker is missing (the default when the `CI` environment variable is `true`), or
`-PrequireDocker=false` to skip when it is missing even on CI. In the `exposed` and `testing` modules a
guard fails an integration task that ran no tests and logs a warning with the skip reason when tests were skipped.
The database image tags come from the `db-*` versions in `gradle/libs.versions.toml` and are the supported database
range. Raising or lowering one changes what the library supports: update the README table under
`## Supported versions` in the same change (`checkReadmeDatabases` fails otherwise).

The build compiles with a Java 17 toolchain; pass `-PtestJdk=21` to run the tests on another JDK.

## Benchmarks

`./gradlew benchmarkTest` runs the quick timing budgets (tests tagged as benchmarks). `./gradlew :core:jmh :exposed:jmh`
runs the JMH benchmarks and writes the results to `build/reports/jmh` of each module. Pass
`-PjmhIncludes=<regex>` to run only the benchmarks that match, for example `-PjmhIncludes=Checksum`. Timing
numbers depend on the machine, so compare runs from the same one.

## New Exposed releases

The `Exposed latest` workflow runs every Monday and on demand. It reads the latest stable Exposed 1.x
release from Maven Central and runs the unit and integration tests against it on JVM 17 and 21, without
changing the version catalog. It has read-only permissions and uses no secrets. To run it by hand, open
Actions, choose "Exposed latest" and "Run workflow"; the optional `version` input tests a specific 1.x release.

To try a release locally:

```bash
./gradlew testCandidate integrationTestCandidate -PexposedCandidate=1.x.y
```

The candidate tasks exist only when `-PexposedCandidate` is set. The value must be an Exposed 1.x release.

Moving the catalog is always a deliberate change, never automatic:

- Green: open a change that raises `exposed-newest` in `gradle/libs.versions.toml`, and `exposed-current`
  if the release becomes the reference version. Update the "Supported versions" table in the README
  (`checkReadmeVersions` enforces that it matches the catalog) and add a CHANGELOG entry.
- Red: open an issue that names the failing tasks and JDKs. The catalog stays as it is until the
  incompatibility is understood and fixed or documented.
- Raising `exposed-lowest` drops support for older versions and is a breaking change.

## Releasing

Releases go to Maven Central through the Central Portal. The `Release` workflow never publishes on its own: it uploads
a signed bundle, and a maintainer presses Publish in the Portal.

One-time setup by the repository owner:

- Create a Central Portal account and verify the namespace `io.github.mrlarkyy`.
- Create a GPG key, publish its public part to a key server, and create a Portal user token.
- Create the environment `release` in the repository settings (add required reviewers if wanted) and store these
  secrets in it: `SIGNING_KEY` (the armored private key), `SIGNING_PASSWORD`, `CENTRAL_TOKEN_USERNAME` and
  `CENTRAL_TOKEN_PASSWORD`. `SIGNING_KEY_ID` is optional; leave it out unless the key needs it, and then use the
  last 8 hex digits of the key id. A secret that is empty counts as not set.

For each release:

1. Set `version=X.Y.Z` in `gradle.properties`, and in the CHANGELOG rename `## [Unreleased]` to
   `## [X.Y.Z] - YYYY-MM-DD` and add a fresh empty `## [Unreleased]` above it. Commit and merge.
2. Run `./gradlew build apiCheck`.
3. Run `./gradlew publishToMavenLocal -Dmaven.repo.local="$PWD/build/m2-dry-run"` and inspect the jars, POMs and `.module`
   files under `build/m2-dry-run`. Without `SIGNING_KEY` nothing is signed and no secret is needed.
4. Tag the commit `vX.Y.Z` and push the tag.
5. Run the `Release` workflow from the Actions tab with the version `X.Y.Z`. It refuses a version that does not
   match `gradle.properties`, a SNAPSHOT, and any artifact without a signature.
6. Check the deployment in the Central Portal and press Publish.
7. Set `version` to the next `-SNAPSHOT` and commit.

The build itself publishes to a local staging directory only; a release version cannot be staged without
`SIGNING_KEY`.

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

## Databases tested

| Database   | How it runs                        | Versions tested                                  |
|------------|------------------------------------|--------------------------------------------------|
| PostgreSQL | Testcontainers (needs Docker)      | oldest 15 and newest 19                          |
| MySQL      | Testcontainers (needs Docker)      | oldest 8.4 and newest 9.7                        |
| MariaDB    | Testcontainers (needs Docker)      | oldest 10.11 and newest 12.3                     |
| SQLite     | in process, no Docker              | sqlite-jdbc 3.50.1.0 (oldest) to 3.54.1.0        |
| H2         | in process, no Docker              | H2 2.2.220 (oldest) to 2.5.252                   |

The container versions are the `db-*` entries in `gradle/libs.versions.toml`. The in-process drivers run in the
normal test tasks on the newest declared version, and `testEmbeddedLowest` runs the unit tests against the oldest
declared H2 and sqlite-jdbc. A change that touches dialect behaviour needs a test on every dialect it affects.
The supported version tables live in the README under `## Supported versions`.

## Testcontainers and Docker

The PostgreSQL, MySQL and MariaDB integration tests use Testcontainers (version in `gradle/libs.versions.toml`) and
need a running Docker daemon. The unit tests and the SQLite and H2 tests do not need Docker.

- Without Docker the container tests are skipped locally with a message, and `build` still passes.
- `-PrequireDocker=true` makes a missing Docker daemon a failure instead of a skip. It is the default when the
  `CI` environment variable is `true`.
- `-PrequireDocker=false` skips the container tests when Docker is missing, also on CI.
- Run `./gradlew integrationTest` with Docker available before you open a pull request that changes runner,
  locking or drift behaviour.

## Reporting issues

Use the issue templates. A bug report needs the exposed-shift version or commit, the Exposed version, the database and
its version, the JDBC driver, the JVM, minimal steps to reproduce, and the expected and actual behaviour. Remove
passwords, tokens and JDBC URLs with credentials from logs before you paste them. The
[documentation](docs/README.md) and its troubleshooting page may already answer the question.

## Pull requests

- Branch from `main` and keep the change focused.
- Run `./gradlew build` and, for a public API change, `./gradlew apiCheck` (see Guidelines for `apiDump`).
- Add an entry under `## [Unreleased]` in the CHANGELOG for a change users can see.
- A new Kotlin block in the README or in `docs/` needs a matching `// readme:` region in the example tests, so the
  text and the tested code cannot differ. The version tables stay in the README; the docs link to them.
- Fill in the pull request template.

## Code of conduct

This project follows the [Code of Conduct](CODE_OF_CONDUCT.md). By taking part you agree to it.

## Security

Report vulnerabilities privately as described in the [security policy](SECURITY.md), never in a public issue.
