# sala-android

The Android app of [sala](https://github.com/howardpark-ai/salamander): sala's web screen with native Google sign-in, keyboard images and notifications, and a hands-free voice session that runs as a phone call. It is made for one person's own sala server, so you need your own to use it. The words the app shows are Korean.

## Quick start

You need JDK 17 and the Android SDK (`ANDROID_HOME`; platform 37, build tools 36).

```bash
./gradlew :app:testDebugUnitTest   # unit tests
bash scripts/build-check-apk.sh    # debug APK against an example deployment
```

A release build needs your own deployment and signing key: see [docs/build.md](docs/build.md).

## Main parts

- `app/src/main/kotlin/ai/salamander/app/`: the sala screen (`screen/`), sign-in (`signin/`), notifications (`push/`), record upload (`files/`) and the app's own update (`update/`).
- `app/src/main/kotlin/ai/salamander/app/core/`: plain JVM rules of the call (log, schedule, recognizer, WAV, zip).
- `app/src/main/kotlin/ai/salamander/app/call/`: the call screen and its foreground service.
- `scripts/`: build, signing key and the emulator check.

## Documentation

- [Build and release](docs/build.md)
- [The sala screen](docs/sala-screen.md)
- [The page contract](docs/page-bridge.md)
- [Sign-in](docs/sign-in.md)
- [The call screen](docs/call-screen.md)
- [Records and updates](docs/records-and-updates.md)
- [Emulator check](docs/emulator-check.md)
- [Changelog](CHANGELOG.md)

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).

## License

[MIT](LICENSE)
