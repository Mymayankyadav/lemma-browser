# BF6 Companion landing

B34 adds the Companion's Live and Hand-off modes. B35 connects drawing attachments and read-only marks to the Companion. The landing branch merges B34 at `3425e0a` and B35 at `33d695e`, in order, from main at `84d1985`.

## Merge resolutions

- `FixtureTest.java` retains the B38 research tests and all B35 drawing, capture and mark entry points.
- `MainActivity.kt` retains the tab-group import and the shell resource alias used by B35.
- `testing/build.gradle` registers both the B40 screenshot checks and B35 drawing checks and includes both sets of Android sources.

## Verification

Device verification and BF5 integration are pending.
