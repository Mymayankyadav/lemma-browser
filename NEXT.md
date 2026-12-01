# Browser Kit development queue

| Item | Entry condition | Completion evidence |
| --- | --- | --- |
| B5 · Build foundation | Owner records D5 dependencies and D15 licence | Gradle wrapper, sample, synthetic fixture server, unit tests, lint and instrumentation pass on a clean machine. See [build scope](docs/B5.md). |
| B2 · Versions and size | B5 | Publish the exact compatible GeckoView/Android Components versions, measured arm64 APK size and dependency verification metadata. |
| B1 · Background rendering | B5 | Record behaviour with the screen on and locked on the target device. |
| B3 · Input behaviour | B5 | Record the sample app's input behaviour on controlled fixtures and the target device. |
| B4 · Request guard | B5 | Test that disallowed requests are blocked and report coverage and gaps on controlled fixtures. |

Log each spike independently. Subsequent browser features depend on the applicable measurements.
