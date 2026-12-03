# Working on Lemma Browser Kit

Use [NEXT.md](NEXT.md) for item scope, dependencies and acceptance. Before claiming work, check current PRs, CI, review findings and upstream dependencies. Handle critical failures first, then dependency-ready items with disjoint write scopes.

## Claims and handoffs

- Keep claim, heartbeat, transfer and handoff records in private coordination. One approved claim and one PR per item. The Owner authorizes transferable claims. Reuse the existing branch and PR on an authorized transfer.
- Sign in within five minutes of assignment and wait for the orchestrator's acknowledgement before starting. Edit the same heartbeat record every 15 minutes while assigned. Record progress, the head under test and any CI or review wait there.
- The orchestrator may revoke the claim 30 minutes after the last acknowledged sign-in or heartbeat. The Owner may order immediate reassignment. Missed sign-in triggers a check, never a duplicate assignment. Before enabling a replacement to write, verify the previous session stopped or isolate the work. Give every assignment and transfer a distinct generation. Before editing, pushing, changing PR state or reporting a verdict, confirm that the acknowledged generation authorizes the action. Stop writes if the claim changed or cannot be confirmed.
- On an ordinary handoff, stop writes and provide the item, existing PR, exact head, scope delivered, checks and evidence, findings and remaining gates. Obtain acknowledgement of the evidence and handoff before treating the handoff as complete. A new claimant signs in and waits for fresh acknowledgement.

## Implementation and review

- Submit one complete initial implementation commit with affected tests and a `docs/current/<item>.md` note. Further commits require a real CI failure, an actionable review finding, or a specifically authorized completion exception documented privately. Run affected checks locally and reserve full end-to-end runs for hosted CI.
- The author records the outcome against the exact head. Every final SHA needs a fresh independent GPT-6.2 Astra Max review. Route actionable findings to the existing claimant and obtain fresh sign-off after any change. Only the current acknowledged author marks their PR ready. Required Owner review and repository protections still apply.
- Obtain Owner review for changes to CI, rule enforcement, the guard or approval UI. Obtain Owner approval for new dependencies and licence decisions. Preserve MPL-2.0, verified dependency pins and browser privacy boundaries.
- Keep the existing unit, lint, synthetic fixture instrumentation and arm64 size checks with strict dependency verification. Leave merges, releases and deployments to the existing authorization process.
- Use synthetic fixtures for public validation. Keep personal configuration and signing material in their private locations. Obtain separate approval for any restricted work before implementation or testing.
