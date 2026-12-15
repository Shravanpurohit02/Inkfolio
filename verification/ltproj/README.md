# LiquidText decoder verification

This verification harness targets the supplied `Shekh Mohamad Faizal.ltproj` archive. It compiles the production `LtprojInkStrokeDecoder.kt` with the Kotlin compiler and a tiny JVM-only substitute for Android's Base64 API, then validates all ten `InkSubArchives` referenced by `Entities.json` and all twelve `InkLinks`.

Run from any directory:

```bash
bash verification/ltproj/verify_supplied_archive.sh "/path/to/Shekh Mohamad Faizal.ltproj"
```

Expected result for the supplied archive:

- 10 referenced ink blobs
- 518 decoded strokes
- 55,685 decoded ink point samples
- 3 distinct stroke colours
- 12 InkLink records, 36 link strokes, 1,929 link point samples
- malformed/truncated payload checks rejected

This is a JVM regression test for the binary decoder and the supplied archive. It is not a substitute for an Android Gradle build or visual placement validation. `AndroidBase64JvmStub.kt` is test-only and must not be copied into the Android app's production source set.
