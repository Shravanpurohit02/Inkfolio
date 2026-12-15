# LiquidText `.ltproj` import foundation

## Implemented in this source snapshot

- The document picker accepts PDFs and `.ltproj` files.
- Import copies the original archive into app-private storage and validates ZIP paths, archive limits, the entity manifest, and embedded PDF headers.
- Embedded PDFs are resolved by LiquidText document ID and FileID, not by title alone.
- A project and its extracted documents are committed together in one project-catalog write.
- A versioned annotation sidecar records decoded highlights, ink strokes, ink-link geometry, and link endpoints while preserving the original archive as the byte-for-byte authority.
- Sidecar version 2 also preserves the LiquidText entity graph required for future reconstruction: desktop/workspace/page records, document records, multi-document view state, ink surfaces, ink subarchive metadata, links, and endpoints. Large preview images and encoded `InkStrokeList` values are omitted from the sidecar; the originals remain in the retained `.ltproj` archive.
- FileProvider exposes only the app-private `imported_ltproj/` subtree to the app's document reader.
- Workspace-ink auditing is non-destructive. It does not inject unverified LiquidText coordinates into native per-document snapshots.

## Explicitly not implemented

This is not full LiquidText parity. The current import extracts PDFs and preserves source annotations and workspace metadata, but it does not yet render LiquidText highlights or ink as editable DocumentWorkspace annotations. Exact coordinate transforms, native workspace layout reconstruction, native editable link reconstruction, and `.ltproj` export remain unimplemented. This is intentional: copying workspace strokes into every imported document would duplicate content and could place it incorrectly. The importer does not claim lossless round-trip compatibility; the retained original archive is the source of truth.

## Validation

The standalone decoder regression harness in `verification/ltproj/` targets `Shekh Mohamad Faizal.ltproj`, not the Jubilant FoodWorks sample. It validates the observed binary ink format, not Android runtime rendering or workspace placement.

A full Android Gradle build must be run in the project's Android build environment after applying changes. A successful decoder harness alone is not proof of an Android compile or visual fidelity.
