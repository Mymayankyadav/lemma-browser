# BF3 network guard and lookup recipes

BF3 adds the B13 network guard, then the B20 lookup runtime that uses its
read-only mode. The branch starts at B6 PR #3.

- [B13 network guard](B13.md) records the blocking listener, B11 rule handoff,
  payment denial, owner takeover, audit and latency evidence.
- [B20 lookup recipe runtime](B20.md) records the isolated reader, bounded
  recipes, GET-only network control, public readability and I6 fixtures.

The production Kotlin and WebExtension assets use the scoped Gradle include
documented in the member notes. The rule, request and recipe fixture checks
also run under the repository's ordinary `:testing:check` task.

Default Android build registration awaits scope confirmation for the Kotlin
host's `browser-core/build.gradle` and `browser-core/src/main/AndroidManifest.xml`.

Device tests not runnable here (no KVM). The scoped build assembles the B13
instrumentation APK for a device with the existing GeckoView pin.
