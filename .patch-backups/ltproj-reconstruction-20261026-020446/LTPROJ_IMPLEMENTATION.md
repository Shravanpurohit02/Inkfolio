# LiquidText `.ltproj` import foundation

## Implemented in this source snapshot

- The document picker accepts PDFs and `.ltproj` files.
- Import copies the original archive into app-private storage and validates the ZIP structure, manifest, archive limits, and embedded PDF headers.
- Embedded PDFs are resolved by LiquidText document ID and FileID, not by title alone.
- A project and all extracted documents are added to the project catalog in one committed catalog write.
- A loss-aware annotation sidecar records decoded highlight, ink, and link data while retaining the original archive as authoritative.
- FileProvider exposes only the app-private `imported_ltproj/` subtree to the app's document reader.
- The standalone ink decoder regression harness validates the supplied archive.

## Verified against the supplied sample archive

- 10 referenced ink subarchives
- 518 ink strokes and 55,685 point samples
- 3 distinct stroke colours
- 12 ink links, 36 link strokes, and 1,929 path points
- malformed/truncated protobuf payload rejection

## Not implemented yet

This is not full LiquidText parity. The current import path extracts documents and preserves annotation information, but it does not render imported LiquidText highlights or ink as editable DocumentWorkspace annotations. Exact coordinate transforms, multi-document workspace content migration, native editable link reconstruction, and `.ltproj` export remain unimplemented. The importer does not claim lossless round-trip compatibility.

## Android build status

A full Android Gradle build could not be verified in the available environment because Gradle 8.14.3 is not cached and `services.gradle.org` could not be resolved. The standalone decoder regression test is not a substitute for an Android compile or runtime import test.
