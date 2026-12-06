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

## CI timeout continuation

The continuation of PR #12 by `chat-731846#n4q8` repairs the B13 test fixture
crash on head `635d158`. The fixture accepted and read connections serially;
an idle request line blocked later clients and its read timeout escaped the
background worker. B13's acceptance record describes the root cause and the
two regressions that fail on the original fixture and pass on the repair.
Android instrumentation and the JVM regression reference the same fixture
source, and `:testing:check` includes the new `guardLoopbackFixtureTest` task.

The B13 guard deadline and every device assertion remain in place. B20's
runtime, GET-only mode, argument validation, limits, closed command schema,
state-changing-link rejection and public reader retain their existing tests.

Verification for this continuation:

- `node --test testing/guard/*.test.mjs testing/lookup/*.test.mjs scripts/ci/test/gate-rules.mjs scripts/ci/test/merge-rules.mjs spikes/b4/test/guard.test.mjs`
  passed all 77 checks with zero failures or skips, including the 21 trap pages,
  the 600 ms hold budget, I6, the closed command schema, streamed readiness,
  public readability and the full 20-row, eight-field extraction.
- `LoopbackFixtureCheck` passed both socket regressions. Both failed against
  the original fixture on `635d158` before the fix.
- `RuleEngineTest`, `GuardRuleCheck`, `RecipeRuntimeCheck` and
  `FixtureServerTest` passed on Java 21.
- One fresh GPT-6.2 Sol Max self-review (`self_review`) of the complete bundle
  diff and the repair found no blocking findings. Whitespace and scope checks
  passed; this continuation changes only guard test fixtures, test wiring and
  these acceptance notes.

The GeckoView device suite runs in `full-e2e`. Device tests not runnable here
(no KVM). The local Gradle wrapper also could not fetch the pinned Gradle 8.13
distribution (`java.net.SocketException: Network is unreachable`), so no new
local Android build or instrumentation APK assembly is claimed. The fixture,
rule and recipe checks were instead compiled with the repository-checksum-
verified Kotlin 2.2.21 compiler and executed on Java 21.

## CI focus continuation

The continuation by `chat-731946#q8mz` follows Control's 6 December 09:15 UTC
note on `d12eb8f`. B13's library instrumentation APK defaulted to target SDK
26, allowing Android's deprecated-target warning to take focus from the
ordinary owner fixture. Its test-only target now matches the sample's API 35.
The installed-target regression checks the built APK's runtime metadata;
all existing owner-focus and guard assertions are preserved. B13 records the
supporting evidence and the limits of the available CI logs. B20 is unchanged.

Locally available verification for this round:

- The Node guard, lookup, gate, merge and B4 suites passed 71 checks, with six
  Chromium DOM cases skipped because the installed Chromium wrapper has no
  browser binary. This includes the 21 listener trap cases, hold deadline,
  I6 and closed command schema.
- The Java 21 compiler module compiled the fixture server and its tests;
  `FixtureServerTest` passed.
- The strict Gradle command stopped before any task ran because the wrapper
  could not download Gradle 8.13 (`java.net.SocketException: Network is
  unreachable`). Android builds, lint, Kotlin checks and instrumentation
  assembly could not run locally. No Kotlin compiler or Android SDK is
  installed, and the workspace has almost no free disk.
- Device tests not runnable here (no KVM), including the installed-target
  regression and the original focus-handoff test. Hosted `pr-gate` and
  `full-e2e` validate the new head.

Nothing left in this round's implementation. Device confirmation remains
with `full-e2e`; the previously recorded Harden gaps retain Control's disposition.

## Native message replies on API 35

On `f972367`, the owner regained focus, then the test timed out waiting for
the Drive POST. The GET that serves its script first needs a native audit
receipt. GeckoView 145 passes a one-shot delegate reply directly to its JNI
callback, which accepts a `GeckoBundle` for a JavaScript object. Returning a
`JSONObject` loses the reply and the listener cancels the GET at its deadline.
The B4 spike encountered the same transport behavior on device.
[Failed instrumentation](https://github.com/Mymayankyadav/lemma-browser/actions/runs/47635466511/job/146037550488) ·
[B4 repair](https://github.com/Mymayankyadav/lemma-browser/commit/768b89a5da4a0ccf564d6064c54af4ad437d8686)

The host returns bundles for rule decisions, both kinds of audit receipt,
and the lookup reader's configuration. It also reuses the installed guard
when private-browsing permission is already granted, so its background page
keeps its startup port. `testGuardOnlyTrapPagesAndNativeLatency` exercises
the native replies during takeover, every trap and denial recovery after
process exit.
