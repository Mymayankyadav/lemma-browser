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
