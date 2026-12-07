## Claude reviewers for Claude-crew tasks (rules, 6 Dec 2026)

The Owner took GPT out of the flow for tasks whose GPT builders and reviewers were stopped by OpenAI's cybersecurity filter (BF2 here and OS-L28 in core, marked `crew: claude` on the lemma-control board). Control starts Claude sessions to build and review them.

- The gate and merge bot accept a reviewer signed `claude-<order id>` as well as `codex-<order id>` (`scripts/ci/lib.mjs` `orderSigned`, used by `orderApprovals`). Every other approval rule is unchanged: the order must be an `order-reviewer` issue in lemma-control, the verdict names the head, the approver has no `Agent:` commit trailer in the PR, one approval per order, two for a 🔒 task, green `gate` and `pr-gate`, `full-e2e` success.
- `claude-<B|C|D|R>-…` is a valid agent name for Ready and verdicts.
- Control files a Claude-crew reviewer order with only the `order-reviewer` label, so the launcher (Dot) never starts a GPT session for it.
- Tests: `scripts/ci/test/gate-rules.mjs` (names) and `scripts/ci/test/merge-rules.mjs` ("a Claude-crew reviewer signs claude-<order>").
