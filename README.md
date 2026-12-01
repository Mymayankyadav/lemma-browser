# Lemma Browser Kit

This repository is intended to host the Kotlin Android browser library and its sample app. The first deliverable is B5 in the personal OS plan.

B5 depends on owner decisions D5 (Android dependencies) and D15 (the browser kit licence). The proposed licence is MPL-2.0. The kit's build, dependency pins, sample APK and CI are pending those decisions.

See [B5 acceptance and scope](docs/B5.md).

## Local browser fixture

From the repository root, start the synthetic two-page catalogue with Python 3.

```sh
python3 -m http.server --bind 127.0.0.1 --directory testing/fixtures 8765
```

Open `http://127.0.0.1:8765/` and follow the book link. This fixture gives the future sample app a stable page title, relative navigation and back history to check before using external sites.
