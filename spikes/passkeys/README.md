# B26 site passkey fixture

This opt-in Android spike uses the same GeckoView and Play services FIDO2 artifacts as `browser-core` under strict dependency verification. Both APK variants use `org.lemma.browser.b26` and the same debug signing key. Install them in turn so the package and signer stay fixed across the comparison.

- `stock` opens the page through the current Lemma `ProfileManager.openPersonal` host.
- `probe` opens the fixture in GeckoView with the two Android Credential Manager permissions, visibility for the Play services package, and a Google Play services activity-result delegate. Native buttons call Android Credential Manager with the fixture's web origin, or the Play services privileged-browser FIDO2 client. They make the provider result observable alongside GeckoView's WebAuthn result.

The server serves a synthetic site and keeps challenges and public keys in memory. The GeckoView and native sign-in trials use the Chrome reference. Chrome can also verify a passkey from a successful creation trial in the spike. The server checks origin, RP ID, challenge, credential ID, user verification, and the assertion signature. A fresh process starts an empty run.

## Build and run the automated tests

Use JDK 21, Android SDK Platform 36, Build Tools 35.0.0 and Node.js 22 or later. From the repository root:

```sh
node --test spikes/passkeys/fixture/fixture.test.mjs
./gradlew --dependency-verification strict -I spikes/passkeys/include.gradle \
  :b26:assembleStockDebug :b26:assembleProbeDebug \
  :b26:assembleStockDebugAndroidTest :b26:assembleProbeDebugAndroidTest \
  :b26:lintStockDebug :b26:lintProbeDebug
node spikes/passkeys/fixture/server.mjs
```

With one authorized disposable Android API 35+ test device attached, run the following from another shell. `PasskeyFixtureTest` checks that Gecko's secure context exposes WebAuthn and rejects a foreign RP for both operations, that the installed variants have the expected permissions, and that the Credential Manager adapter submits the same client data bytes it hashed for the provider. It uses a synthetic loopback page and requires no account or authenticator.

```sh
adb reverse --no-rebind tcp:8876 tcp:8876
./gradlew --dependency-verification strict -I spikes/passkeys/include.gradle :b26:connectedStockDebugAndroidTest
./gradlew --dependency-verification strict -I spikes/passkeys/include.gradle :b26:connectedProbeDebugAndroidTest
adb reverse --remove tcp:8876
```

## Owner run on the Android 16 POCO

Use a test profile with Google Password Manager enabled, a synthetic account and a working screen lock. The owner confirms credential prompts on the phone. Record the POCO model, Android release and API, Play services and Chrome versions, and the checkout SHA. The fixture keeps only synthetic public credential material. Share the `LemmaB26` and fixture-server status lines and the provider name shown for each prompt. Keep account identifiers and credential data out of the evidence.

Immediately after each verified creation in the spike, reopen Chrome's `/reference` page. Select the matching **Lemma browser host**, **GeckoView probe host**, **Credential Manager**, or **Play services FIDO2** credential and tap **Sign in with selected passkey**. Collect `B26 reference get verified using <route>` and confirm which provider supplied the selection. The two Gecko hosts use separate synthetic user handles. Check each successful creation before starting the next case so the evidence identifies the trial that created the key.

1. Start the fixture server and open its `/reference` page in Chrome on the POCO. For a loopback smoke run, attach the POCO with ADB, add the loopback forwarding and use `http://localhost:8876/reference`. Tap **Create fixture passkey**, select Google Password Manager, then keep **Chrome reference** selected and tap **Sign in with selected passkey**. The server must log `B26 reference create verified` and `B26 reference get verified`. Use this same process and exact origin for all subsequent attempts.
2. Install the stock APK with `adb install -r spikes/passkeys/build/outputs/apk/stock/debug/b26-stock-debug.apk`. Open **Lemma B26 passkey fixture**. Tap **Sign in with reference passkey**, then **Create fixture passkey**, completing any Google Password Manager prompts. Record each status and the provider shown, or the absence of a chooser.
3. Replace the stock APK with `adb install -r spikes/passkeys/build/outputs/apk/probe/debug/b26-probe-debug.apk`. Repeat the two page buttons. Then try **Credential Manager get** and **Credential Manager create**, followed by **Play services FIDO2 get** and **Play services FIDO2 create**. Report which prompts open and whether Google Password Manager is selected. Individual errors do not invalidate a passing Chrome control. A Gecko `fido2-ui launched` line identifies a Gecko request that reached Play services UI. The direct controls distinguish that UI and result from Credential Manager errors even when Gecko returns a generic WebAuthn error.
4. Include the positive Chrome control in the redacted evidence. Repeat cases where the prompt was canceled or left open before classifying them. Remove any ADB forwarding added for the run and delete the synthetic test passkeys through the provider.

```sh
adb shell getprop ro.product.model
adb shell getprop ro.build.version.release
adb shell getprop ro.build.version.sdk
adb shell dumpsys package com.google.android.gms | rg -m 1 'versionName='
adb shell dumpsys package com.android.chrome | rg -m 1 'versionName='
adb logcat -d -v time -s LemmaB26:I '*:S'
git rev-parse HEAD
```

Use an owned test hostname with a valid HTTPS certificate for the site passkey result. A passing loopback Chrome control only establishes that Chrome accepted that loopback origin. Play services documents HTTPS for normal browser RP contexts. Repeat loopback failures on HTTPS before classifying a route. Point the hostname's reverse proxy at the loopback server and preserve the original `Host` header. Set the same origin at fixture startup and APK build time, and start the Chrome control at `$B26_ORIGIN/reference`.

```sh
export B26_ORIGIN=https://passkeys.example.test  # Replace with your controlled test hostname.
./gradlew --dependency-verification strict -I spikes/passkeys/include.gradle \
  -Pb26Origin="$B26_ORIGIN" :b26:assembleStockDebug :b26:assembleProbeDebug
node spikes/passkeys/fixture/server.mjs
```

A verified page assertion proves the selected credential signed that challenge. The direct Credential Manager probe supplies the fixture's browser client-data hash and verifies assertions using those same client data bytes, as GeckoView does. For registration, a successful provider response and fixture registration checks are followed by a Chrome sign-in with that same key from Google Password Manager to establish web interoperability.
