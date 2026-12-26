# Rules for agent sessions

Read [README.md](README.md) and [CONTRIBUTING.md](CONTRIBUTING.md) first.
The documents in `docs/` say how each part behaves.

## Layout

- `app/src/main/kotlin/ai/salamander/app/`: `screen/` (the web screen), `signin/`, `push/`, `update/`, `files/` (file chooser, record upload), and beside them `SalaApp`, `SalaHttp` and `Prefs`.
- `app/src/main/kotlin/ai/salamander/app/call/`: the call screen and its foreground service.
- `app/src/main/kotlin/ai/salamander/app/core/`: plain JVM rules of the call.
- `app/src/debug/` holds the test page of the emulator check; `app/src/release/` answers with no test page.

## Code

- Put a decision in a plain object or class that the JVM unit tests run without an Android runtime (`SalaLogic`, `BrowserSignIn`, and `AppUpdate`, which takes only constants from `Intent` and `PackageInstaller`), and cover it with a unit test.
- Keep the Android half (activity, service, receiver) thin: it gathers the facts, asks the rules and acts on the answer.
- The call classes (`call/` and `core/`) open no network connection and use no code of the app outside those two packages. `CallClassesOpenNoNetworkTest` checks this.
- Never log a cookie, ID token, nonce, sign-in code, verifier, push address or key.
- A page address goes into a log only through `SalaLogic.redact`, which drops the query and fragment.
- Server names come from `BuildConfig`. Do not write a deployment's domain, board names, keys or client ids into the repository.
- Tests use invented data, such as `example.test` hosts.
- A new permission changes the list in `scripts/build.sh` and in [docs/call-screen.md](docs/call-screen.md).

## Check

```bash
./gradlew :app:testDebugUnitTest   # unit tests
bash scripts/build-check-apk.sh    # debug APK against an example deployment
bash scripts/emulator-check.sh     # real emulator, needs KVM; see docs/emulator-check.md
```

## Versions

- A release raises `versionCode` and `versionName` in `app/build.gradle.kts`; the app's update takes only a higher `versionCode`.
- Add the change to [CHANGELOG.md](CHANGELOG.md) under its version.
