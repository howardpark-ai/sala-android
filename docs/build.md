# Build and release

Android 10 or newer installs the app; the speech recognizer gets the app's own recording only on Android 13 or newer, and language switching and the on-device language list need 14. Versions are pinned in `gradle/libs.versions.toml` and the Gradle wrapper (`distributionSha256Sum`).

## Debug build

`bash scripts/build-check-apk.sh` needs nothing of yours. It is signed with Android's debug key, talks to the example deployment in `app/build.gradle.kts` (`example.test`) and holds the test page the emulator check uses. It is never handed out.

## Release build

`bash scripts/build.sh` runs the unit tests, builds the signed APK into `out/sala-android.apk`, checks with `aapt2` that it asks for exactly the nine permissions in [The call screen](call-screen.md), and prints its size and SHA-256.

It reads the signing folder, `~/.android-signing/call-test` or the path in `CALLTEST_SIGNING_DIR`:

| File | What it holds |
| --- | --- |
| `call-test.p12`, `password` | the signing key, made once by `scripts/ensure-keystore.sh` |
| `web-client-id` | the Google web client id of the sign-in (first line) |
| `deployment.properties` | the server's names; a release build fails without it |

`deployment.properties`:

```properties
domain=example.test
boards=alpha,beta-dev,gamma-team
```

`domain` is the domain the app's hosts sit under (`sala-app.`, `board-app.`, `stackshot.` and `sala.`), and `boards` names the three boards whose links the app opens.

Android installs an update over an installed copy only when it carries the same key: if the signing folder is lost, the app has to be removed from the phone first, and its recordings go with it.

## Unsigned build for a signer

The `release-unsigned` workflow runs on `main` only. It runs `bash scripts/build.sh --unsigned`, encrypts the APK with [age](https://age-encryption.org) to the signer's public key and uploads it as the artifact `sala-android-unsigned`, so this build needs no signing key.

The two secrets belong to the `signer-inputs` environment, whose deployment branches are limited to `main`.

| Repository setting | Kind | What it holds |
| --- | --- | --- |
| `SIGNER_AGE_RECIPIENT` | variable | the signer's age public key; the job is skipped while it is unset |
| `ANDROID_DEPLOYMENT_PROPERTIES` | environment secret | the text of `deployment.properties` |
| `ANDROID_WEB_CLIENT_ID` | environment secret | the line of `web-client-id` |

Encryption hides the file but does not say who made it: anyone can encrypt to a public key. Before signing, the signer takes the artifact only from a push or manual run of this workflow on this repository's `main`.
