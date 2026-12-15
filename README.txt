DocumentWorkspace — LiquidText native workspace ink restoration patch

Files in this patch are overlay files. Extract this ZIP into the DocumentWorkspace
project root, preserving the app/src/... directory structure.

What this patch changes
1. Decodes the packed LiquidText workspace stroke colour using the ABGR channel
   order confirmed by the supplied workspace preview, then writes Android ARGB.
2. Treats the supplied workspace PageConfiguration dimensions as height=1400,
   width=850. This is supported by the actual rendered ink layout and the archive
   preview. Point arrays remain in their original X/Y order.
3. Validates that all workspace strokes belong to exactly one known WorkspacePage
   and that every point falls inside that page's dimensions. Unsupported or
   inconsistent archives are not natively restored; their original archive and
   sidecar remain preserved.
4. Converts workspace ink into native AnnotationSpace.WORKSPACE strokes and saves
   them in the active named project workspace. It does not put these strokes in
   the PDF/document page-ink collection and therefore does not duplicate them
   independently across the nine imported PDFs.
5. Uses a compact imported-project persistence path: the shared ink is stored once
   in the named-workspace snapshot; per-document snapshots retain page ink but
   omit duplicate workspace strokes, objects and connections. Existing projects
   continue using the original persistence path.
6. Uses the native pen rendering fallback because the validated LiquidText fields
   do not expose native pressure, point timestamps, or brush width: width=3,
   opacity=1, pressure=1, timestamp=0. This is explicitly not pixel-identical
   brush dynamics. The original .ltproj and loss-aware sidecar remain authoritative.
7. Starts the native workspace camera at (0,0), zoom=0.5 so more of the tall page
   is visible on a phone. No speculative LiquidText ViewState transform is applied.

Verified against Jubilant Foodworks Suit.ltproj
- ZIP integrity: passed
- Workspace page: 850 x 1400 (portrait)
- Workspace ink: 1,123 strokes, 180,048 points
- Raw X range: 94.7145 .. 808.6620
- Raw Y range: 73.9241 .. 1368.7560
- Points outside 850 x 1400 page: 0
- Workspace ink subarchives: 6
- Source packed colour: 0xFF0000FF
- Android ARGB after source-channel conversion: 0xFFFF0000 (red)
- Portrait rendering from the original X/Y point arrays reproduces the handwriting
  layout seen in the LiquidText workspace preview.

Build status
The restorer Kotlin file passed a standalone Kotlin syntax/type check against
minimal Android/model API stubs. A full Android Gradle build could not be run in
this environment because the Gradle 8.14.3 distribution was not cached and network
access to services.gradle.org was unavailable. Run the project's normal Android
build in the user's configured Android/Termux environment before installing.

Important
This patch is based on the supplied Jubilant Foodworks Suit archive. It includes
strict page/attachment validation and intentionally refuses native restoration
when an archive does not match the verified single-workspace-page geometry.
