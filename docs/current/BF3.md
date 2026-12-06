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
The Chromium fixtures use the DevTools pipe with separate startup and
evaluation deadlines. The guard regression verifies
individual denial replay after a listener restart, with stable destinations
and an independent writer for a denial in flight. The recipe fixture streams
readiness markup under the production response policy and exercises the
maximum link extraction. The Android test suite covers the Drive touch
handoff, native navigation refusals, the audit journal, audit phases across
Binder, receipt acknowledgement, and paged recipe results.
The existing `:sample:assembleDebugAndroidTest` and
`:sample:connectedDebugAndroidTest` entry points include the separate
GeckoView guard test APK.

Nothing left for beta acceptance. B13 and B20 record the Harden follow-ups and
their reproductions under “Known gaps (Harden)”. [Control triage](https://github.com/Mymayankyadav/lemma-control/blob/89bb5068ae94f4a3c7027b35246facfc66073e76/specs/BF3.md#L61)

The GeckoView device suite is assembled and runs in `full-e2e`. Device tests
not runnable here (no KVM).
