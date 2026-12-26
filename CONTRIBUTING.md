# Contributing

- Work on a branch and open a pull request against `main`; title it `type(scope): subject`.
- Run `./gradlew :app:testDebugUnitTest :app:lintDebug detekt` and `bash scripts/ktlint-added-lines.sh origin/main` before you push. CI runs the unit tests, Android Lint, detekt, ktlint, ShellCheck of the device scripts and the emulator check on every pull request. Lint (errors and warnings alike, the newer-version checks left off) and detekt fail only on a finding that is not in their baseline under `config/`; ktlint fails only on a line the pull request adds or moves.
- Words the app shows go in `app/src/main/res/values/strings.xml`. Code and tests read them by resource name.
- Tests use invented data: `example.test` hosts, `user@example.test` addresses, the boards in `app/build.gradle.kts`.
- Do not commit keys, client ids, `deployment.properties` or anything else that belongs to one deployment.
- The call classes (everything outside `sala/`) open no network connection; a unit test checks their imports.
