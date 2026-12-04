## Browser Kit queue reconciliation

| Existing PR | Evidence and next gate |
| --- | --- |
| #1 B5, #2 B2 | Merged. Preserve the synthetic hosted fixture checks, verified release train and arm64 size budget. |
| #3 B6 | Draft with green foundation and arm64 jobs. Owner acceptance of profile enforcement remains open. |
| #4 B4 | Draft with green fixture and arm64 jobs and bounded prototype review. Owner guard acceptance remains open. |
| #5 B11 | Draft with green rules, foundation and arm64 jobs. Integration with A5 remains a synthetic proposal pending shared-format and rule review. |
| #6 B3, #7 B1 | Drafts with green foundation and arm64 jobs. Evidence covers owned-view input and passive unlocked fixture behavior, respectively. |
| #8 B7 | Draft at `47520512`, stacked on B6. Green foundation and arm64 jobs and a bounded manual-tab review cover the tab tray subset. The B6 acceptance and remaining B7 shell gates still apply. |

Start with critical failures or open review findings on current heads. If clear, verify the existing bounded results in disjoint scopes. B12 remains at fixture design until B4 is accepted and the test-only permission scope is approved. Use the [queue](../../NEXT.md) to check remaining dependencies and obtain acknowledgement before starting.
