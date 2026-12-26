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

- `app/src/main/kotlin/hp/ops/calltest/sala/`: the sala screen, sign-in, notifications, record upload and the app's own update.
- `app/src/main/kotlin/hp/ops/calltest/core/`: plain JVM rules of the call (log, schedule, recognizer, WAV, zip).
- The other classes beside them: the call screen and its foreground service.
- `scripts/`: build, signing key and the emulator check.

## Documentation

- [Build and release](docs/build.md)
- [The sala screen](docs/sala-screen.md)
- [Sign-in](docs/sign-in.md)
- [The call screen](docs/call-screen.md)
- [Records and updates](docs/records-and-updates.md)
- [Emulator check](docs/emulator-check.md)
- [Changelog](CHANGELOG.md)

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).

## License

[MIT](LICENSE)
