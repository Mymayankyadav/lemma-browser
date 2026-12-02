# Lemma Browser Kit

B5 builds a Kotlin Android library and a minimal Compose sample. The sample opens the repository's two-page catalogue in a private GeckoView session. The activity always opens the same fixture, including when launched by another app.

## Build and test

Install JDK 21, Android SDK Platform 36 and Build Tools 35.0.0. Point `ANDROID_HOME` at the SDK. Use the checked-in wrapper from the repository root.

```sh
./gradlew --dependency-verification strict :testing:check :browser-core:assembleDebug :sample:assembleDebug :sample:testDebugUnitTest :browser-core:lintDebug :sample:lintDebug
```

To run the sample, start the server in a terminal.

```sh
./gradlew :testing:startFixtureServer
```

In a second terminal, start an Android emulator, then run the readiness and device checks. The server binds to host loopback on port 8765. An explicit ADB reverse maps the emulator's loopback port to the host port.

```sh
adb reverse tcp:8765 tcp:8765
./gradlew --dependency-verification strict :testing:checkFixtureServer :sample:connectedDebugAndroidTest
adb reverse --remove tcp:8765
```

The host probe expects HTTP 200 and the exact readiness marker. Instrumentation requests the same endpoint from inside Android, launches the sample and checks the page title reported by Gecko. Stop the fixture task with Ctrl-C when finished.

## Scope and licensing

`browser-core` owns the GeckoView and session lifecycle. `sample` hosts it with Compose. `testing` serves only the checked-in synthetic pages and readiness marker. B2 will qualify the GeckoView and Android Components release train and measure the APK.

Kit source is licensed under MPL-2.0. The Gradle wrapper retains its upstream licence and notices. See [LICENSE](LICENSE), [wrapper notices](gradle/wrapper/NOTICE) and [B5 scope](docs/B5.md).
