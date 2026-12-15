package com.smartnotes.documentworkspace.importer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Durable link between a catalog project and its loss-aware LiquidText import.
 * Coordinates are deliberately not converted into native strokes here.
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
        require(projectId.isNotBlank()) { "Project ID is required." }
        require(imported.annotationManifest.isFile) {
            "Annotation manifest missing: ${imported.annotationManifest.absolutePath}"
        }
        require(imported.originalArchive.isFile) {
            "Original archive missing: ${imported.originalArchive.absolutePath}"
        }

        val directory = File(context.filesDir, DIRECTORY)
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Could not create annotation registry directory.")
        }

        val index = File(directory, INDEX_FILE)
        val root = if (index.isFile) {
            try {
                JSONObject(index.readText(Charsets.UTF_8))
            } catch (e: Exception) {
                throw IOException("Annotation registry is corrupt; existing file preserved.", e)
            }
        } else {
            JSONObject().put("schemaVersion", SCHEMA_VERSION)
                .put("projects", JSONArray())
        }
        if (root.optInt("schemaVersion", -1) != SCHEMA_VERSION) {
            throw IOException("Unsupported annotation registry schema.")
        }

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

        val previousRecords = root.optJSONArray("projects") ?: JSONArray()
        val updatedRecords = JSONArray()
        for (i in 0 until previousRecords.length()) {
            val old = previousRecords.optJSONObject(i) ?: continue
            if (old.optString("projectId") != projectId) updatedRecords.put(old)
        }
        updatedRecords.put(json)
        root.put("projects", updatedRecords)

        val temp = File(directory, "$INDEX_FILE.tmp")
        val previous = File(directory, "$INDEX_FILE.previous")
        try {
            temp.writeText(root.toString(2), Charsets.UTF_8)
            if (previous.exists() && !previous.delete()) {
                throw IOException("Could not remove stale index backup.")
            }
            if (index.exists() && !index.renameTo(previous)) {
                throw IOException("Could not preserve existing index.")
            }
            if (!temp.renameTo(index)) {
                if (previous.exists()) previous.renameTo(index)
                throw IOException("Could not commit annotation registry.")
            }
            if (previous.exists()) previous.delete()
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
            if (item.optString("projectId") != projectId) continue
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
        return null
    }
}
