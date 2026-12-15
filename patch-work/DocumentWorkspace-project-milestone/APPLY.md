# DocumentWorkspace project-management milestone — partial eraser patch

This patch implements sampled partial erasing in the PDF and workspace ink layers. It is based on `DocumentWorkspace-stylus-input-updated-source.zip`.

## Apply
From the project root, extract this ZIP with overwrite enabled, then run:

```sh
bash ./gradlew :app:assembleDebug --no-daemon
```

The patch preserves unaffected stroke runs and creates separate stroke IDs for the remaining fragments. Validate with both sparse and dense strokes, pen pressure, undo/redo, and reopening a saved project.

## Important scope status
This is the first code tranche only. It does not yet implement the requested dedicated import/export/share screen, full incoming `.ltproj` handling, or translation of LiquidText workspace objects into native persisted workspace objects. Those features must not be treated as completed by applying this patch. The available environment could not download the Gradle wrapper distribution, so compilation was not verified here.
