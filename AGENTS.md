# Lemma Browser Kit · agent rules (v4)

The rules are in https://github.com/Mymayankyadav/lemma-control/blob/main/RULES.md. Builders follow `roles/BUILDER.md`, reviewers `roles/REVIEWER.md`. Your task spec is `specs/<ID>.md` there. This file only adds facts about this repository. It changes only through a `rules:` PR by `Mymayankyadav`.

## Repository facts

- Kotlin Android library on GeckoView and selected Mozilla Android Components; licence MPL-2.0 (D15).
- Build and unit tests: `./gradlew test lint`. Fixture instrumentation (emulator, API 35 x86_64) runs once per PR head in `full-e2e`, started when Ready, `gate` and `pr-gate` are green on that head (alongside the review); run it locally only if you changed instrumented code.
- Emulator check before Ready (Mayank, 6 Dec 2026): Codex and chat environments have no emulator. After a push, add the label `e2e-check` to run the instrumentation on your head in GitHub Actions. A PR body line `Emulator tests: FixtureTest#testName, FixtureTest` runs only those tests and posts the status `e2e-check`. Without that line the whole `full-e2e` runs, and the merge bot accepts its result for that head. The label removes itself; add it again after your next push. At most one check per push.
- Dependency verification is strict (`gradle/verification-metadata.xml`). A new dependency must be named in the spec.
- Security-sensitive modules (🔒 tasks need two approvals): `rules/`, `guard-extension/`, `approvals-ui/`, `agent/classify/`, `agent/StepRunner*`.
- Synthetic fixtures only. No personal accounts, devices or live sites in tests.
- Protected paths (only a `rules:` PR by `Mymayankyadav`): `AGENTS.md`, `.github/**`, `ci/**`, `scripts/ci/**` and the APK budget `spikes/b2/check_apk_size.py` (`ci/gate.json`). Changes to `gradle/verification-metadata.xml`, `gradle/libs.versions.toml` or Gradle dependency lines need a spec that names the dependency under `Dependencies:`.
- Security invariants: see `RULES.md`.

## CI (rules v4)

- `gate` runs on every push and takes about a minute. It checks:
  - the title is `<ID> <title>` and line 1 is `Task: <ID> · Agent: <name>`;
  - the task is known and open, with one PR per task;
  - the changes stay inside the spec's Scope;
  - protected paths and dependencies.
  When it fails, one PR comment names the rule and how to comply.
- `pr-gate` runs only with the `ready` label: build, JVM unit tests and lint (`./gradlew :testing:check :sample:testDebugUnitTest :browser-core:lintDebug :sample:lintDebug` and the assemble tasks), plus the gate's own tests.
- Once Ready, `gate` and `pr-gate` are green on a head and no Rework names it, the merge bot starts `full-e2e` once on that head, while the review runs (Mayank, 9 Dec 2026; before, it waited for the approvals) (fixture instrumentation on API 35 and the arm64 APK budget), unless an `e2e-check` full run has already posted `full-e2e` there.
- CI merges when all of these hold:
  - `gate`, `pr-gate` and `full-e2e` are green;
  - Ready and the approvals name the head;
  - the PR has `ready` and no `hold`.
  Any push voids Ready and the approvals.
