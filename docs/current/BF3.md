# BF3 network guard and lookup recipes

BF3 adds the B13 network guard, then the B20 lookup runtime that uses its
read-only mode. The branch includes B6 through its merge to `main` in PR #3.

- [B13 network guard](B13.md) records the blocking listener, B11 rule handoff,
  payment denial, owner takeover, audit and latency evidence.
- [B20 lookup recipe runtime](B20.md) records the isolated reader, bounded
  recipes, GET-only network control, public readability and I6 fixtures.

The standard browser-core build packages the Kotlin host and WebExtension.
The Kotlin host build registers the scoped guard and recipe sources. Its
manifest registers separate Drive and recipe processes for consuming apps.

The rule, request and recipe fixture suites run under `:testing:check`.
The Chromium fixtures use the DevTools pipe. The guard regression verifies
individual denial replay after a listener restart. The recipe fixture streams
readiness markup under the production response policy. The Android test suite
also covers the Drive touch handoff, the native audit journal and receipt
acknowledgement by the audit sink.
The existing `:sample:assembleDebugAndroidTest` and
`:sample:connectedDebugAndroidTest` entry points include the separate
GeckoView guard test APK.

Nothing left in the implementation. The GeckoView device suite is assembled
and runs in `full-e2e`. Device tests not runnable here (no KVM).
