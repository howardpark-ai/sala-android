# Contributing

- Work on a branch and open a pull request against `main`; title it `type(scope): subject`.
- Run `./gradlew :app:testDebugUnitTest` before you push. CI runs the unit tests and the emulator check on every pull request.
- Words the app shows go in `app/src/main/res/values/strings.xml`. Code and tests read them by resource name.
- Tests use invented data: `example.test` hosts, `user@example.test` addresses, the boards in `app/build.gradle.kts`.
- Do not commit keys, client ids, `deployment.properties` or anything else that belongs to one deployment.
- The call classes (everything outside `sala/`) open no network connection; a unit test checks their imports.
