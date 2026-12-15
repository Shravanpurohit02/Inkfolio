package com.smartnotes.documentworkspace.importer

import android.content.Context
import com.smartnotes.core.model.AnnotationSpace
import com.smartnotes.core.model.DocumentId
import com.smartnotes.core.model.InkTool
import com.smartnotes.core.model.ProjectId
import com.smartnotes.core.model.StrokeId
import com.smartnotes.core.model.StrokePoint
import com.smartnotes.documentworkspace.persistence.PersistedWorkspaceState
import com.smartnotes.documentworkspace.persistence.PersistedWorkspaceStroke
import com.smartnotes.documentworkspace.persistence.ProjectCatalogProject
import com.smartnotes.documentworkspace.persistence.WorkspacePersistence
import org.json.JSONObject
import java.io.File

internal object LtprojNativeWorkspaceRestorer {

    data class Result(
        val strokeCount: Int,
        val pointCount: Int,
        val warning: String? = null
    )

    private const val WORKSPACE_COORDINATES = "WORKSPACE_COORDINATES"
    private const val DEFAULT_STROKE_WIDTH = 2.5f
    private const val DEFAULT_COLOR_ARGB = -14671840 // opaque dark grey

    fun restoreWorkspaceInk(
        context: Context,
        project: ProjectCatalogProject,
        annotationManifest: File
    ): Result {
        require(annotationManifest.isFile) {
            "LiquidText annotation sidecar does not exist."
        }
        require(project.id.isNotBlank()) {
            "Imported project has an empty ID."
        }

        val root = JSONObject(annotationManifest.readText(Charsets.UTF_8))
        val records = root.optJSONArray("inkStrokes")
            ?: return Result(0, 0, "Sidecar has no inkStrokes array.")

        val strokes = ArrayList<PersistedWorkspaceStroke>()
        var totalPoints = 0
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY

        for (recordIndex in 0 until records.length()) {
            val record = records.optJSONObject(recordIndex) ?: continue

            // Do not promote document or unknown coordinate spaces to workspace ink.
            if (record.optString("coordinateSpace") != WORKSPACE_COORDINATES) {
                continue
            }

            val sourcePoints = record.optJSONArray("points") ?: continue
            val points = ArrayList<StrokePoint>(sourcePoints.length())

            for (pointIndex in 0 until sourcePoints.length()) {
                val point = sourcePoints.optJSONObject(pointIndex) ?: continue
                val x = point.optDouble("x", Double.NaN)
                val y = point.optDouble("y", Double.NaN)

                if (!x.isFinite() || !y.isFinite()) continue
                if (x < -Float.MAX_VALUE || x > Float.MAX_VALUE) continue
                if (y < -Float.MAX_VALUE || y > Float.MAX_VALUE) continue

                val fx = x.toFloat()
                val fy = y.toFloat()

                points += StrokePoint(
                    x = fx,
                    y = fy,
                    pressure = 1f,
                    timestampNanos = 0L
                )
                minX = minOf(minX, fx)
                minY = minOf(minY, fy)
            }

            if (points.isEmpty()) continue

            val subArchiveId = record.optString("subArchiveId")
                .takeIf(String::isNotBlank)
                ?: "archive-$recordIndex"
            val strokeIndex = record.optInt("strokeIndex", recordIndex)
            val color = if (record.isNull("colorArgb")) {
                DEFAULT_COLOR_ARGB
            } else {
                record.optLong("colorArgb", DEFAULT_COLOR_ARGB.toLong()).toInt()
            }

            strokes += PersistedWorkspaceStroke(
                id = StrokeId("ltproj-$subArchiveId-$strokeIndex"),
                points = points,
                tool = InkTool.PEN,
                width = DEFAULT_STROKE_WIDTH,
                opacity = 1f,
                colorArgb = color,
                coordinateSpace = AnnotationSpace.WORKSPACE
            )
            totalPoints += points.size
        }

        if (strokes.isEmpty()) {
            return Result(
                0,
                0,
                "No strokes were classified as workspace-coordinate ink."
            )
        }

        if (project.documents.isEmpty()) {
            return Result(0, 0, "Imported project contains no documents.")
        }

        val persistence = WorkspacePersistence(context)
        val projectId = ProjectId(project.id)

        // WorkspaceView draws at world coordinates minus camera position.
        // This camera offset places the minimum decoded coordinates near the viewport
        // origin without altering the stored source points.
        val cameraX = (minX - 24f).toDouble()
        val cameraY = (minY - 24f).toDouble()

        for (document in project.documents) {
            val documentId = DocumentId(document.documentId)

            // Never replace a snapshot if this project/document already has workspace data.
            val existing = persistence.load(projectId, documentId)
            val state = if (existing != null) {
                existing.copy(
                    strokes = (existing.strokes + strokes)
                        .distinctBy { it.id.value }
                )
            } else {
                PersistedWorkspaceState(
                    projectId = projectId,
                    documentId = documentId,
                    sourceUri = document.sourceUri,
                    displayName = document.displayName,
                    cameraX = cameraX,
                    cameraY = cameraY,
                    zoom = 1.0,
                    objects = emptyList(),
                    connections = emptyList(),
                    strokes = strokes,
                    documentStrokes = emptyList()
                )
            }

            persistence.saveProjectSnapshot(state)
        }

        android.util.Log.i(
            "DocumentWorkspace",
            "LIQUIDTEXT_WORKSPACE_INK_RESTORED " +
                "project=${project.id} documents=${project.documents.size} " +
                "strokes=${strokes.size} points=$totalPoints"
        )

        return Result(strokes.size, totalPoints)
    }
}
