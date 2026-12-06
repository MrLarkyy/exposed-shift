## What and why

Describe the change and the problem it solves.

## Checklist

- [ ] `./gradlew build` passes (compile, ktlint, API check, tests)
- [ ] `./gradlew apiCheck` passes; `apiDump` was run only for a deliberate API change
- [ ] Behaviour changes are tested on the databases they touch (see the dialect matrix in CONTRIBUTING.md)
- [ ] `CHANGELOG.md` has an entry under `## [Unreleased]`
- [ ] Docs under `docs/` and the README are updated; every new Kotlin block has a tested `// readme:` region
- [ ] No secrets, JDBC URLs with credentials or local paths in the change
