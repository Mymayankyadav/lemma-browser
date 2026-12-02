# Build inputs

JDK 21 runs Gradle 8.13. The wrapper distribution SHA-256 is committed in `wrapper/gradle-wrapper.properties`. The wrapper JAR SHA-256 is `81a82aaea5abcc8ff68b3dfcb58b3c3c429378efd98e7433460610fecd7ae45f`. Both match [Gradle's release checksums](https://gradle.org/release-checksums/).

B5 pins GeckoView `145.0.20251124145406` for the synthetic sample. The AAR SHA-256 is `4389e04f6089e4095ed606707e5c4ed6449d0cfa7f26814226f3983f69bb1613`, checked against [Mozilla's published digest](https://maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview/145.0.20251124145406/geckoview-145.0.20251124145406.aar.sha256). Mozilla artifacts resolve exclusively from Mozilla's Maven repository. B2 owns compatibility and size qualification before broader browsing.

Gradle verifies fetched build plugins, dependency metadata and artifacts against `verification-metadata.xml`. Generate candidate hashes only for an intentional dependency update, independently check the publisher's digests where available, review the metadata diff, and run the build again in strict mode. CI consumes the committed file.
