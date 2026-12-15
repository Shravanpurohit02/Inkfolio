#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail

ROOT="/storage/emulated/0/CodeOnTheGoProjects/DocumentWorkspace"
cd "$ROOT"

MAIN="app/src/main/java/com/smartnotes/documentworkspace/MainActivity.kt"
IMPORTER_DIR="app/src/main/java/com/smartnotes/documentworkspace/importer"
REGISTRY="$IMPORTER_DIR/LtprojProjectAnnotationRegistry.kt"

[[ -f "$MAIN" ]] || { echo "ERROR: MainActivity.kt not found: $MAIN"; exit 1; }
[[ -f "$IMPORTER_DIR/LtprojArchiveImporter.kt" ]] || {
  echo "ERROR: Current LtprojArchiveImporter.kt not found; refusing to patch a stale checkout."
  exit 1
}
grep -q 'annotationManifest' "$MAIN" || {
  echo "ERROR: MainActivity.kt does not contain the expected ltproj import flow; no files changed."
  exit 1
}
grep -q 'createProjectWithDocuments' "$MAIN" || {
  echo "ERROR: Project catalog creation anchor not found; no files changed."
  exit 1
}

STAMP="$(date +%Y%m%d-%H%M%S)"
BACKUP_DIR="backups/ltproj-annotation-registry-$STAMP"
mkdir -p "$BACKUP_DIR"
cp -p "$MAIN" "$BACKUP_DIR/MainActivity.kt"
[[ ! -f "$REGISTRY" ]] || cp -p "$REGISTRY" "$BACKUP_DIR/LtprojProjectAnnotationRegistry.kt"

cat > "$REGISTRY" <<'KOTLIN'
package com.smartnotes.documentworkspace.importer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Project-scoped index for annotations imported from LiquidText archives.
 *
 * The index deliberately stores the manifest reference and source counts rather than
 * fabricating native Stroke objects from coordinates whose coordinate system has not
 * been verified. Each entry is keyed by the stable catalog project ID.
 */
object LtprojProjectAnnotationRegistry {
    private const val DIRECTORY = "ltproj_project_annotations"
    private const val INDEX_FILE = "index.json"
    private const val SCHEMA_VERSION = 1

    data class Record(
        val projectId: String,
        val importId: String,
        val title: String,
        val manifestPath: String,
        val originalArchivePath: String,
        val documentCount: Int,
        val highlightCount: Int,
        val inkStrokeCount: Int,
        val inkPointCount: Int,
        val inkLinkCount: Int,
        val workspacePageCount: Int,
        val unresolvedInkArchiveCount: Int,
        val importedAtEpochMillis: Long
    )

    @Synchronized
    @Throws(IOException::class)
    fun register(
        context: Context,
        projectId: String,
        imported: LtprojArchiveImporter.ImportedProject
    ): Record {
        require(projectId.isNotBlank()) { "Project ID must not be blank." }
        require(imported.importId.isNotBlank()) { "Import ID must not be blank." }
        require(imported.annotationManifest.isFile) {
            "Annotation manifest does not exist: ${imported.annotationManifest.absolutePath}"
        }
        require(imported.originalArchive.isFile) {
            "Original .ltproj archive does not exist: ${imported.originalArchive.absolutePath}"
        }

        val directory = File(context.filesDir, DIRECTORY)
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Could not create project annotation directory.")
        }
        val index = File(directory, INDEX_FILE)
        val root = if (index.isFile) {
            try {
                JSONObject(index.readText(Charsets.UTF_8))
            } catch (e: Exception) {
                throw IOException("Project annotation index is corrupt; original file was preserved.", e)
            }
        } else {
            JSONObject().put("schemaVersion", SCHEMA_VERSION).put("projects", JSONArray())
        }

        if (root.optInt("schemaVersion", -1) != SCHEMA_VERSION) {
            throw IOException("Unsupported project annotation index schema.")
        }

        val records = root.optJSONArray("projects") ?: JSONArray()
        val record = Record(
            projectId = projectId,
            importId = imported.importId,
            title = imported.title,
            manifestPath = imported.annotationManifest.absolutePath,
            originalArchivePath = imported.originalArchive.absolutePath,
            documentCount = imported.documents.size,
            highlightCount = imported.highlightCount,
            inkStrokeCount = imported.decodedStrokeCount,
            inkPointCount = imported.decodedPointCount,
            inkLinkCount = imported.inkLinkCount,
            workspacePageCount = imported.workspacePageCount,
            unresolvedInkArchiveCount = imported.unresolvedInkArchiveCount,
            importedAtEpochMillis = System.currentTimeMillis()
        )

        val json = JSONObject()
            .put("projectId", record.projectId)
            .put("importId", record.importId)
            .put("title", record.title)
            .put("manifestPath", record.manifestPath)
            .put("originalArchivePath", record.originalArchivePath)
            .put("documentCount", record.documentCount)
            .put("highlightCount", record.highlightCount)
            .put("inkStrokeCount", record.inkStrokeCount)
            .put("inkPointCount", record.inkPointCount)
            .put("inkLinkCount", record.inkLinkCount)
            .put("workspacePageCount", record.workspacePageCount)
            .put("unresolvedInkArchiveCount", record.unresolvedInkArchiveCount)
            .put("importedAtEpochMillis", record.importedAtEpochMillis)

        val updated = JSONArray()
        for (i in 0 until records.length()) {
            val old = records.optJSONObject(i) ?: continue
            if (old.optString("projectId") != projectId) updated.put(old)
        }
        updated.put(json)
        root.put("projects", updated)

        // Atomic replacement: a failed write leaves the previous index intact.
        val temp = File(directory, "$INDEX_FILE.tmp")
        try {
            temp.writeText(root.toString(2), Charsets.UTF_8)
            if (index.exists() && !index.delete()) {
                throw IOException("Could not replace the existing project annotation index.")
            }
            if (!temp.renameTo(index)) {
                throw IOException("Could not commit the project annotation index.")
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
        return record
    }

    @Synchronized
    fun find(context: Context, projectId: String): Record? {
        if (projectId.isBlank()) return null
        val index = File(File(context.filesDir, DIRECTORY), INDEX_FILE)
        if (!index.isFile) return null
        val root = try {
            JSONObject(index.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            return null
        }
        if (root.optInt("schemaVersion", -1) != SCHEMA_VERSION) return null
        val records = root.optJSONArray("projects") ?: return null
        for (i in 0 until records.length()) {
            val item = records.optJSONObject(i) ?: continue
            if (item.optString("projectId") == projectId) {
                return Record(
                    projectId = item.optString("projectId"),
                    importId = item.optString("importId"),
                    title = item.optString("title"),
                    manifestPath = item.optString("manifestPath"),
                    originalArchivePath = item.optString("originalArchivePath"),
                    documentCount = item.optInt("documentCount"),
                    highlightCount = item.optInt("highlightCount"),
                    inkStrokeCount = item.optInt("inkStrokeCount"),
                    inkPointCount = item.optInt("inkPointCount"),
                    inkLinkCount = item.optInt("inkLinkCount"),
                    workspacePageCount = item.optInt("workspacePageCount"),
                    unresolvedInkArchiveCount = item.optInt("unresolvedInkArchiveCount"),
                    importedAtEpochMillis = item.optLong("importedAtEpochMillis")
                )
            }
        }
        return null
    }
}
KOTLIN

python3 - "$MAIN" <<'PY'
from pathlib import Path
import re, sys
path = Path(sys.argv[1])
text = path.read_text()
call = "LtprojProjectAnnotationRegistry.register(this, catalogProject.id, imported)"
if call in text:
    print("Registry call already exists; leaving MainActivity unchanged.")
    raise SystemExit(0)

# Locate the project creation assignment and insert registration after the complete
# createProjectWithDocuments(...) expression, including multiline argument lists.
pattern = re.compile(
    r'(?P<indent>^[ \t]*)val catalogProject =\s*\n?[ \t]*projectCatalogPersistence\.createProjectWithDocuments\(',
    re.M
)
m = pattern.search(text)
if not m:
    print("ERROR: Could not safely locate `val catalogProject = projectCatalogPersistence.createProjectWithDocuments(...)`.")
    print("The new registry file was created, but MainActivity was not modified.")
    raise SystemExit(2)

# Parse balanced parentheses from the call's opening parenthesis, respecting strings/comments.
open_pos = text.find("(", m.start())
depth = 0
i = open_pos
in_string = False
triple = False
escaped = False
line_comment = False
block_comment = False
while i < len(text):
    c = text[i]
    n = text[i+1] if i+1 < len(text) else ""
    if line_comment:
        if c == "\n": line_comment = False
    elif block_comment:
        if c == "*" and n == "/":
            block_comment = False
            i += 1
    elif in_string:
        if triple:
            if text[i:i+3] == '"""':
                in_string = False
                triple = False
                i += 2
        elif escaped:
            escaped = False
        elif c == "\\":
            escaped = True
        elif c == '"':
            in_string = False
    else:
        if c == "/" and n == "/":
            line_comment = True
            i += 1
        elif c == "/" and n == "*":
            block_comment = True
            i += 1
        elif text[i:i+3] == '"""':
            in_string = True
            triple = True
            i += 2
        elif c == '"':
            in_string = True
        elif c == "(":
            depth += 1
        elif c == ")":
            depth -= 1
            if depth == 0:
                i += 1
                break
    i += 1

if depth != 0:
    print("ERROR: Could not parse project creation call; MainActivity was not modified.")
    raise SystemExit(2)

indent = m.group("indent")
insert = "\n" + indent + "LtprojProjectAnnotationRegistry.register(this, catalogProject.id, imported)"
text = text[:i] + insert + text[i:]
path.write_text(text)
print("Inserted project annotation registration after catalog project creation.")
PY

# Add the required import only if it is not already present.
if ! grep -q '^import com\.smartnotes\.documentworkspace\.importer\.LtprojProjectAnnotationRegistry$' "$MAIN"; then
  python3 - "$MAIN" <<'PY'
from pathlib import Path
import sys
p=Path(sys.argv[1]); s=p.read_text()
anchor='import com.smartnotes.documentworkspace.importer.LtprojArchiveImporter'
if anchor not in s:
    raise SystemExit("ERROR: Could not find LtprojArchiveImporter import; add LtprojProjectAnnotationRegistry import manually.")
s=s.replace(anchor, anchor+'\nimport com.smartnotes.documentworkspace.importer.LtprojProjectAnnotationRegistry', 1)
p.write_text(s)
PY
fi

echo
echo "=== PATCH SUMMARY ==="
echo "Backup: $BACKUP_DIR"
echo "New file: $REGISTRY"
git diff -- "$MAIN" 2>/dev/null || true
echo
echo "=== BUILD ==="
bash ./gradlew :app:assembleDebug --no-daemon
