# B40 Android screenshot goldens

The six PNG assets come from `lemma-control` commit `17de422` on `assets-v9`, under `plan/v9/v8-reference/screens`. `band`, `approval`, and `payment` correspond to `native-drive-phone`, `native-approval-phone`, and `native-payment-phone`. Each is the original 390 × 844 PNG in its day or night variant.

`B40SurfaceScreenshotTest` draws `DriveChrome` at 390 × 844 and 160 dpi with the production Drive band, passkey approval, and payment hand-over. It compares the captured bitmap to these goldens. The web page and address chip are synthetic local views so the surfaces can be drawn without a website or credentials. The approval uses the bundled rule engine and a fixed clock with one minute remaining.

The comparisons cover the solid fill across each full surface, the band divider, the rounded contours of the sheets and controls, and the vertical sheet and table borders. The goldens retain the v8 web text raster and control order. The comparison omits glyph matching and the surrounding web page. It measures each semantic region independently so the prescribed v9 button sizes, different approval detail rows, countdown, and explicit Stop text can change the row heights and button widths. View checks separately validate the required copy, touch targets, action order, 56 dp band, sheet insets, and clearance above the address chip.

```sh
./gradlew :sample:connectedDebugAndroidTest -x :browser-core:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=org.lemma.browser.sample.B40SurfaceScreenshotTest
```
