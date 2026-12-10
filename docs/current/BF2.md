# BF2 · Page maps, step runner and driving

BF2 contains B12 (page maps), B14 (trusted steps) and B15 (native driving and
approval chrome). Implementation and review history are in
[PR #11](https://github.com/Mymayankyadav/lemma-browser/pull/11).
[BB59](BB59.md) records every issue #59 note's current-main check, fix or
decision, regression and current verification status. Historical CI results
do not establish a pass for later heads.

## Behavior and evidence

| Member | Behavior | Evidence |
| --- | --- | --- |
| B12 | Refs, roles, names, states, autocomplete, type and form action/method; viewport/page/element/delta scopes; bounded maps; shadows and same-origin frames. | [B12](B12.md); pagemap fixtures cover ordinary controls, scope/delta lifecycle, layout and budget. |
| B12 privacy | Mask sensitive controls and known echoes. Visible text, native values and names need paint/reachability proof. Full/cropped capture needs fresh covers and glyph-ink proof. | Privacy helpers, real map/capture pixels, native witnesses, late-credential and retirement regressions. |
| B14 | Owned navigation/history/tabs, trusted input/scroll/download, single-use proofs, preflight rules and network post-check, audit before result. | [B14](B14.md); StepRunner/native proof tests, Firefox editors and testBf2TrustedStepsAndOwnerPause. |
| B14 ownership | Owner input, keyboard, lifecycle and Stop revoke authority. Sensitive input returns to Owner. Confirmed receipts survive termination while queued input stays revoked. | JVM pause/receipt cases, API 35 interruption and owned-request listener fixtures. |
| B15 | Driving/waiting/Your-turn/owner surfaces; immediate Stop; fresh held previews and exact fields; 400 ms tap guard; two-minute timeout; session consent. | [B15](B15.md); Bf2ApprovalFixture, testBf2HeldGeckoRequestApprovals, approval/listener/JVM tests. |
| B15 presentation | Both token themes, accessible actions, modal focus, IME-aware Give back, rounded legacy Your-turn outline and consent link. | Both-theme fixture checks labels/actions, focus, IME and rendered token pixels. It does not run TalkBack service or assert font metrics. |

## Known gaps (Harden)

These exact cases need decisions; BB59 preserves the privacy policy and records
evidence in its PR body:

- A partly visible fixed caption exports its whole run under the fixed-box rule.
  Reproduction: viewport-edge fixture expects Intersecting fixed heading.
  Choosing clipped-text semantics changes that established rule.
- A short secret masks matches within unrelated labels: known a masks both a
  characters in Catalogue. Length/word-boundary exemptions could disclose it.
- Grouped formData cannot retain interleaving: item=lab&quantity=2&item=a%3Db
  and item=lab&item=a%3Db&quantity=2 have identical grouped fields. Choose a
  grouped preview or a trusted ordered request source.
- An IDNA/ACE hostname is withheld even with no known secret because an
  existing trusted decoder cannot prove its Unicode display. Raw guard
  destinations remain intact; held writes without display proof are refused.

Other recorded gaps outside issue #59 remain:

- Lost native commit reply can yield generic FAILED instead of sensitivity.
  The edit remains guarded, with no unguarded fallback.
- Per-digit code boxes with no known value or sensitivity marker remain ordinary
  digits; recognition belongs to classification (B16).
- Unsupported font features/variations and excessive glyph overhang are omitted.
  Reproduction: a paragraph with font-feature-settings: tnum can be withheld.
- Joined neighboring cells forming a known code or Luhn-valid card can be masked
  conservatively; example: 4111 1111 beside 1111 1111.
- Protected text whose font or shaping cannot be reproduced refuses capture;
  a search value using authored shaping is withheld. Public text remains
  available. BB59 records the raw-run, clipping and native-font recovery checks.
- Other unproved text/crops remain conservatively omitted; source attribution
  and consent are withheld after proof withdrawal.

## Verification

Current commands, results and unavailable runtimes are in
[BB59 Tests run](BB59.md#tests-run). Native-event and padded-frame regressions
fail on unchanged main and pass after fixes. Repaired Chromium fixtures retain
actual-pixel premises and refusal assertions; CI must verify them. Firefox's
known-credential case now selects the textbox explicitly. API 35 covers the
padded trusted click and both-theme approval focus, IME availability and styles.

PR #11 and git retain the original chronology and historical reports.
No old failure is silently converted into a passing result on this head.
