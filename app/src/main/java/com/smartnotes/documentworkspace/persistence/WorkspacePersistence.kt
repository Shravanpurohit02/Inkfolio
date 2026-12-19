package com.smartnotes.documentworkspace.persistence

import android.content.Context
import android.util.Base64
import android.util.JsonWriter
import com.smartnotes.core.model.AnnotationSpace
import com.smartnotes.core.model.ConnectionId
import com.smartnotes.core.model.ConnectionType
import com.smartnotes.core.model.DocumentId
import com.smartnotes.core.model.InkTool
import com.smartnotes.core.model.ProjectId
import com.smartnotes.core.model.SourceAnchor
import com.smartnotes.core.model.Stroke
import com.smartnotes.core.model.StrokeId
import com.smartnotes.core.model.StrokePoint
import com.smartnotes.core.model.TextRange
import com.smartnotes.core.model.TextRect
import com.smartnotes.core.model.WorkspaceBounds
import com.smartnotes.core.model.WorkspaceConnection
import com.smartnotes.core.model.WorkspaceConnectionEndpoint
import com.smartnotes.core.model.WorkspaceObjectId
import com.smartnotes.core.model.WorkspaceObjectType
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

data class PersistedWorkspaceObject(
    val objectId: WorkspaceObjectId,
    val projectId: ProjectId,
    val bounds: WorkspaceBounds,
    val zIndex: Long,
    val type: WorkspaceObjectType,
    val selectedText: String?,
    val sourceAnchor: SourceAnchor?,
    val noteText: String?,
    val linkedExcerptId: WorkspaceObjectId?,
    val tags: List<String> = emptyList(),
    val colorTag: Int = 0xFF4285F4.toInt()
)

data class PersistedWorkspaceConnection(
    val id: ConnectionId,
    val projectId: ProjectId,
    val from: WorkspaceConnectionEndpoint,
    val to: WorkspaceConnectionEndpoint,
    val type: ConnectionType
)

data class PersistedWorkspaceStroke(
    val id: StrokeId,
    val points: List<StrokePoint>,
    val tool: InkTool,
    val width: Float,
    val opacity: Float,
    val colorArgb: Int,
    val coordinateSpace: AnnotationSpace
)

data class PersistedDocumentStroke(
    val pageIndex: Int,
    val id: StrokeId,
    val points: List<StrokePoint>,
    val tool: InkTool,
    val width: Float,
    val opacity: Float,
    val colorArgb: Int,
    val coordinateSpace: AnnotationSpace
)

data class PersistedNamedWorkspace(
    val id: String,
    val name: String,
    val createdAt: Long
)

data class PersistedWorkspaceState(
    val projectId: ProjectId,
    val documentId: DocumentId,
    val sourceUri: String,
    val displayName: String,
    val cameraX: Double,
    val cameraY: Double,
    val zoom: Double,
    val objects: List<PersistedWorkspaceObject>,
    val connections: List<PersistedWorkspaceConnection>,
    val strokes: List<PersistedWorkspaceStroke>,
    val documentStrokes: List<PersistedDocumentStroke>
)

class WorkspacePersistence(val context: Context) {

    companion object {
        private const val PREFS_NAME = "document_workspace_persistence"
        private const val STATE_KEY = "active_workspace"
        private const val PROJECT_STATE_KEY_PREFIX = "project_workspace_"
        private const val PROJECT_DOCUMENT_STATE_KEY_PREFIX =
            "project_document_workspace_"
        private const val NAMED_WORKSPACE_STATE_PREFIX = "named_workspace_state_"
        private const val NAMED_WORKSPACE_CATALOG_PREFIX = "named_workspace_catalog_"
        private const val ACTIVE_NAMED_WORKSPACE_PREFIX = "active_named_workspace_"

        private const val VERSION = 8
        private const val KEY_VERSION = "version"

        private const val KEY_PROJECT_ID = "projectId"
        private const val KEY_DOCUMENT_ID = "documentId"
        private const val KEY_SOURCE_URI = "sourceUri"
        private const val KEY_DISPLAY_NAME = "displayName"
        private const val KEY_CAMERA_X = "cameraX"
        private const val KEY_CAMERA_Y = "cameraY"
        private const val KEY_ZOOM = "zoom"

        private const val KEY_OBJECTS = "objects"
        private const val KEY_OBJECT_ID = "objectId"
        private const val KEY_OBJECT_PROJECT_ID = "objectProjectId"
        private const val KEY_X = "x"
        private const val KEY_Y = "y"
        private const val KEY_WIDTH = "width"
        private const val KEY_HEIGHT = "height"
        private const val KEY_Z_INDEX = "zIndex"
        private const val KEY_SELECTED_TEXT = "selectedText"
        private const val KEY_ANCHOR = "sourceAnchor"
        private const val KEY_OBJECT_TYPE = "objectType"
        private const val KEY_NOTE_TEXT = "noteText"
        private const val KEY_LINKED_EXCERPT_ID = "linkedExcerptId"
        private const val KEY_TAGS = "tags"
        private const val KEY_COLOR_TAG = "colorTag"

        private const val KEY_PAGE_INDEX = "pageIndex"
        private const val KEY_START_CHARACTER = "startCharacter"
        private const val KEY_END_CHARACTER = "endCharacter"
        private const val KEY_ANCHOR_TEXT = "selectedText"
        private const val KEY_CONTEXT_BEFORE = "contextBefore"
        private const val KEY_CONTEXT_AFTER = "contextAfter"
        private const val KEY_TEXT_FINGERPRINT = "textFingerprint"
        private const val KEY_RECTANGLES = "rectangles"
        private const val KEY_RECT_LEFT = "left"
        private const val KEY_RECT_TOP = "top"
        private const val KEY_RECT_RIGHT = "right"
        private const val KEY_RECT_BOTTOM = "bottom"

        private const val KEY_CONNECTIONS = "connections"
        private const val KEY_CONNECTION_ID = "connectionId"
        private const val KEY_CONNECTION_PROJECT_ID = "connectionProjectId"
        private const val KEY_CONNECTION_FROM_OBJECT_ID = "fromObjectId"
        private const val KEY_CONNECTION_DOCUMENT_ID = "connectionDocumentId"
        private const val KEY_CONNECTION_TYPE = "connectionType"
        private const val KEY_CONNECTION_ANCHOR = "connectionAnchor"
        private const val KEY_CONNECTION_TARGET_TYPE = "connectionTargetType"
        private const val KEY_CONNECTION_TARGET_OBJECT_ID =
            "connectionTargetObjectId"
        private const val KEY_CONNECTION_FROM_TYPE =
            "connectionFromType"
        private const val KEY_CONNECTION_TO_TYPE =
            "connectionToType"
        private const val KEY_CONNECTION_FROM_DOCUMENT_ID =
            "connectionFromDocumentId"
        private const val KEY_CONNECTION_TO_DOCUMENT_ID =
            "connectionToDocumentId"
        private const val KEY_CONNECTION_FROM_ANCHOR =
            "connectionFromAnchor"
        private const val KEY_CONNECTION_TO_ANCHOR =
            "connectionToAnchor"
        private const val KEY_CONNECTION_TO_OBJECT_ID =
            "connectionToObjectIdV7"
        private const val KEY_CONNECTION_FROM_OBJECT_ID_V7 =
            "connectionFromObjectIdV7"
        private const val KEY_CONNECTION_FROM_STROKE_ID =
            "connectionFromStrokeId"
        private const val KEY_CONNECTION_TO_STROKE_ID =
            "connectionToStrokeId"
        private const val KEY_CONNECTION_FROM_POINT_INDEX =
            "connectionFromPointIndex"
        private const val KEY_CONNECTION_TO_POINT_INDEX =
            "connectionToPointIndex"
        private const val KEY_CONNECTION_FROM_POINT_X =
            "connectionFromPointX"
        private const val KEY_CONNECTION_FROM_POINT_Y =
            "connectionFromPointY"
        private const val KEY_CONNECTION_TO_POINT_X =
            "connectionToPointX"
        private const val KEY_CONNECTION_TO_POINT_Y =
            "connectionToPointY"

        private const val KEY_STROKES = "strokes"
        private const val KEY_DOCUMENT_STROKES = "documentStrokes"
        private const val KEY_STROKE_PAGE_INDEX = "strokePageIndex"
        private const val KEY_STROKE_ID = "strokeId"
        private const val KEY_STROKE_TOOL = "strokeTool"
        private const val KEY_STROKE_WIDTH = "strokeWidth"
        private const val KEY_STROKE_OPACITY = "strokeOpacity"
        private const val KEY_STROKE_COLOR_ARGB = "strokeColorArgb"
        private const val KEY_STROKE_COORDINATE_SPACE =
            "strokeCoordinateSpace"
        private const val KEY_STROKE_POINTS = "strokePoints"
        private const val KEY_POINT_X = "pointX"
        private const val KEY_POINT_Y = "pointY"
        private const val KEY_POINT_PRESSURE = "pointPressure"
        private const val KEY_POINT_TIMESTAMP_NANOS =
            "pointTimestampNanos"
    }

    /**
     * Serializes workspace state to a compressed Base64 string using streaming
     * to avoid OOM with large workspaces.
     */
    private fun serializeWorkspaceToBase64(
        state: PersistedWorkspaceState,
        includeObjects: Boolean = true,
        includeConnections: Boolean = true,
        includeStrokes: Boolean = true,
        includeDocumentStrokes: Boolean = true,
        cameraX: Double = state.cameraX,
        cameraY: Double = state.cameraY,
        zoom: Double = state.zoom
    ): String {
        val tempFile = File(context.cacheDir, "workspace_${System.currentTimeMillis()}.json.gz")
        try {
            // Write JSON to GZIP file using streaming
            FileOutputStream(tempFile as File).use { fos ->
                GZIPOutputStream(fos).use { gzos ->
                    OutputStreamWriter(gzos, "UTF-8").use { writer ->
                        val jsonWriter = JsonWriter(writer)
                        jsonWriter.setIndent("  ")
                        writeWorkspaceJson(
                            jsonWriter,
                            state,
                            includeObjects,
                            includeConnections,
                            includeStrokes,
                            includeDocumentStrokes,
                            cameraX,
                            cameraY,
                            zoom
                        )
                        jsonWriter.close()
                    }
                }
            }

            // Read compressed file and encode as Base64
            val compressedBytes = tempFile.readBytes()
            return Base64.encodeToString(compressedBytes, Base64.NO_WRAP)
        } finally {
            tempFile.delete()
        }
    }

    /**
     * Deserializes workspace state from a compressed Base64 string.
     */
    private fun deserializeWorkspaceFromBase64(
        base64: String
    ): PersistedWorkspaceState {
        val tempFile = File(context.cacheDir, "workspace_${System.currentTimeMillis()}.json.gz")
        var result: PersistedWorkspaceState? = null
        try {
            // Decode Base64 and write to temp file
            val compressedBytes = Base64.decode(base64, Base64.NO_WRAP)
            tempFile.writeBytes(compressedBytes)

            // Read and parse from GZIP file
            FileInputStream(tempFile as File).use { fis ->
                GZIPInputStream(fis).use { gis ->
                    val content = gis.readBytes().decodeToString()
                    result = decode(JSONObject(content))
                }
            }
        } finally {
            tempFile.delete()
        }
        return result!!
    }

    /**
     * Writes the full workspace JSON to a JsonWriter using streaming to avoid OOM.
     */
    private fun writeWorkspaceJson(
        writer: JsonWriter,
        state: PersistedWorkspaceState,
        includeObjects: Boolean = true,
        includeConnections: Boolean = true,
        includeStrokes: Boolean = true,
        includeDocumentStrokes: Boolean = true,
        cameraX: Double = state.cameraX,
        cameraY: Double = state.cameraY,
        zoom: Double = state.zoom
    ) {
        writer.beginObject()

        writer.name(KEY_VERSION).value(VERSION)
        writer.name(KEY_PROJECT_ID).value(state.projectId.value)
        writer.name(KEY_DOCUMENT_ID).value(state.documentId.value)
        writer.name(KEY_SOURCE_URI).value(state.sourceUri)
        writer.name(KEY_DISPLAY_NAME).value(state.displayName)
        writer.name(KEY_CAMERA_X).value(cameraX)
        writer.name(KEY_CAMERA_Y).value(cameraY)
        writer.name(KEY_ZOOM).value(zoom)

        if (includeObjects) {
            writer.name(KEY_OBJECTS).beginArray()
            state.objects.forEach { objectState ->
                writer.beginObject()
                writer.name(KEY_OBJECT_ID).value(objectState.objectId.value)
                writer.name(KEY_OBJECT_PROJECT_ID).value(objectState.projectId.value)
                writer.name(KEY_X).value(objectState.bounds.x)
                writer.name(KEY_Y).value(objectState.bounds.y)
                writer.name(KEY_WIDTH).value(objectState.bounds.width)
                writer.name(KEY_HEIGHT).value(objectState.bounds.height)
                writer.name(KEY_Z_INDEX).value(objectState.zIndex)
                writer.name(KEY_OBJECT_TYPE).value(objectState.type.name)
                objectState.selectedText?.let {
                    writer.name(KEY_SELECTED_TEXT).value(it)
                }
                objectState.sourceAnchor?.let { anchor ->
                    writer.name(KEY_ANCHOR).beginObject()
                    writer.name(KEY_DOCUMENT_ID).value(anchor.documentId.value)
                    writer.name(KEY_PAGE_INDEX).value(anchor.pageIndex)
                    writer.name(KEY_START_CHARACTER).value(anchor.range.startCharacter)
                    writer.name(KEY_END_CHARACTER).value(anchor.range.endCharacter)
                    writer.name(KEY_ANCHOR_TEXT).value(anchor.selectedText)
                    writer.name(KEY_CONTEXT_BEFORE).value(anchor.contextBefore)
                    writer.name(KEY_CONTEXT_AFTER).value(anchor.contextAfter)
                    writer.name(KEY_TEXT_FINGERPRINT).value(anchor.textFingerprint)
                    writer.name(KEY_RECTANGLES).beginArray()
                    anchor.rectangles.forEach { rect ->
                        writer.beginObject()
                        writer.name(KEY_RECT_LEFT).value(rect.left)
                        writer.name(KEY_RECT_TOP).value(rect.top)
                        writer.name(KEY_RECT_RIGHT).value(rect.right)
                        writer.name(KEY_RECT_BOTTOM).value(rect.bottom)
                        writer.endObject()
                    }
                    writer.endArray()
                    writer.endObject()
                }
                objectState.noteText?.let {
                    writer.name(KEY_NOTE_TEXT).value(it)
                }
                objectState.linkedExcerptId?.let {
                    writer.name(KEY_LINKED_EXCERPT_ID).value(it.value)
                }
                writer.name(KEY_TAGS).beginArray()
                objectState.tags?.forEach { writer.value(it) }
                writer.endArray()
                writer.name(KEY_COLOR_TAG).value(objectState.colorTag)
                writer.endObject()
            }
            writer.endArray()
        } else {
            writer.name(KEY_OBJECTS).beginArray().endArray()
        }

        if (includeConnections) {
            writer.name(KEY_CONNECTIONS).beginArray()
            state.connections.forEach { connection ->
                writer.beginObject()
                writer.name(KEY_CONNECTION_ID).value(connection.id.value)
                writer.name(KEY_CONNECTION_PROJECT_ID).value(connection.projectId.value)
                writer.name(KEY_CONNECTION_TYPE).value(connection.type.name)

                fun writeEndpoint(prefix: String, endpoint: WorkspaceConnectionEndpoint) {
                    val fromPrefix = prefix == "from"
                    val typeKey = if (fromPrefix) KEY_CONNECTION_FROM_TYPE else KEY_CONNECTION_TO_TYPE
                    val docIdKey = if (fromPrefix) KEY_CONNECTION_FROM_DOCUMENT_ID else KEY_CONNECTION_TO_DOCUMENT_ID
                    val anchorKey = if (fromPrefix) KEY_CONNECTION_FROM_ANCHOR else KEY_CONNECTION_TO_ANCHOR
                    val objIdKey = if (fromPrefix) KEY_CONNECTION_FROM_OBJECT_ID else KEY_CONNECTION_TO_OBJECT_ID
                    val strokeIdKey = if (fromPrefix) KEY_CONNECTION_FROM_STROKE_ID else KEY_CONNECTION_TO_STROKE_ID
                    val pointIdxKey = if (fromPrefix) KEY_CONNECTION_FROM_POINT_INDEX else KEY_CONNECTION_TO_POINT_INDEX
                    val pointXKey = if (fromPrefix) KEY_CONNECTION_FROM_POINT_X else KEY_CONNECTION_TO_POINT_X
                    val pointYKey = if (fromPrefix) KEY_CONNECTION_FROM_POINT_Y else KEY_CONNECTION_TO_POINT_Y

                    when (endpoint) {
                        is WorkspaceConnectionEndpoint.DocumentSource -> {
                            writer.name(typeKey).value("DOCUMENT_SOURCE")
                            writer.name(docIdKey).value(endpoint.documentId.value)
                            val anchor = endpoint.sourceAnchor
                            writer.name(anchorKey).beginObject()
                            writer.name(KEY_DOCUMENT_ID).value(anchor.documentId.value)
                            writer.name(KEY_PAGE_INDEX).value(anchor.pageIndex)
                            writer.name(KEY_START_CHARACTER).value(anchor.range.startCharacter)
                            writer.name(KEY_END_CHARACTER).value(anchor.range.endCharacter)
                            writer.name(KEY_ANCHOR_TEXT).value(anchor.selectedText)
                            writer.name(KEY_CONTEXT_BEFORE).value(anchor.contextBefore)
                            writer.name(KEY_CONTEXT_AFTER).value(anchor.contextAfter)
                            writer.name(KEY_TEXT_FINGERPRINT).value(anchor.textFingerprint)
                            writer.name(KEY_RECTANGLES).beginArray()
                            anchor.rectangles.forEach { rect ->
                                writer.beginObject()
                                writer.name(KEY_RECT_LEFT).value(rect.left)
                                writer.name(KEY_RECT_TOP).value(rect.top)
                                writer.name(KEY_RECT_RIGHT).value(rect.right)
                                writer.name(KEY_RECT_BOTTOM).value(rect.bottom)
                                writer.endObject()
                            }
                            writer.endArray()
                            writer.endObject()
                        }
                        is WorkspaceConnectionEndpoint.WorkspaceObject -> {
                            writer.name(typeKey).value("WORKSPACE_OBJECT")
                            writer.name(objIdKey).value(endpoint.objectId.value)
                        }
                        is WorkspaceConnectionEndpoint.WorkspaceInk -> {
                            writer.name(typeKey).value("WORKSPACE_INK")
                            writer.name(strokeIdKey).value(endpoint.strokeId.value)
                            writer.name(pointIdxKey).value(endpoint.pointIndex)
                        }
                        is WorkspaceConnectionEndpoint.WorkspacePoint -> {
                            writer.name(typeKey).value("WORKSPACE_POINT")
                            writer.name(pointXKey).value(endpoint.x)
                            writer.name(pointYKey).value(endpoint.y)
                        }
                    }
                }

                writeEndpoint("from", connection.from)
                writeEndpoint("to", connection.to)
                writer.endObject()
            }
            writer.endArray()
        } else {
            writer.name(KEY_CONNECTIONS).beginArray().endArray()
        }

        if (includeStrokes) {
            writer.name(KEY_STROKES).beginArray()
            state.strokes.forEach { stroke ->
                writeStrokeJson(writer, stroke, includePageIndex = false)
            }
            writer.endArray()
        } else {
            writer.name(KEY_STROKES).beginArray().endArray()
        }

        if (includeDocumentStrokes) {
            writer.name(KEY_DOCUMENT_STROKES).beginArray()
            state.documentStrokes.forEach { stroke ->
                require(
                    stroke.coordinateSpace ==
                        AnnotationSpace.DOCUMENT
                ) {
                    "Only document-space strokes may be persisted as document strokes"
                }
                require(stroke.pageIndex >= 0) {
                    "Document stroke page index must be non-negative"
                }
                writeStrokeJson(writer, stroke, includePageIndex = true)
            }
            writer.endArray()
        } else {
            writer.name(KEY_DOCUMENT_STROKES).beginArray().endArray()
        }

        writer.endObject()
    }

    /**
     * Writes a workspace stroke to JSON.
     */
    private fun writeStrokeJson(
        writer: JsonWriter,
        stroke: PersistedWorkspaceStroke,
        includePageIndex: Boolean = false
    ) {
        writer.beginObject()
        if (includePageIndex) {
            writer.name(KEY_STROKE_PAGE_INDEX).value(0)
        }
        writer.name(KEY_STROKE_ID).value(stroke.id.value)
        writer.name(KEY_STROKE_TOOL).value(stroke.tool.name)
        writer.name(KEY_STROKE_WIDTH).value(stroke.width.toDouble())
        writer.name(KEY_STROKE_OPACITY).value(stroke.opacity.toDouble())
        writer.name(KEY_STROKE_COLOR_ARGB).value(stroke.colorArgb)
        writer.name(KEY_STROKE_COORDINATE_SPACE).value(stroke.coordinateSpace.name)
        writer.name(KEY_STROKE_POINTS).beginArray()
        stroke.points.forEach { point ->
            writer.beginObject()
            writer.name(KEY_POINT_X).value(point.x.toDouble())
            writer.name(KEY_POINT_Y).value(point.y.toDouble())
            writer.name(KEY_POINT_PRESSURE).value(point.pressure.toDouble())
            writer.name(KEY_POINT_TIMESTAMP_NANOS).value(point.timestampNanos)
            writer.endObject()
        }
        writer.endArray()
        writer.endObject()
    }

    /**
     * Writes a document stroke to JSON.
     */
    private fun writeStrokeJson(
        writer: JsonWriter,
        stroke: PersistedDocumentStroke,
        includePageIndex: Boolean = true
    ) {
        writer.beginObject()
        if (includePageIndex) {
            writer.name(KEY_STROKE_PAGE_INDEX).value(stroke.pageIndex)
        }
        writer.name(KEY_STROKE_ID).value(stroke.id.value)
        writer.name(KEY_STROKE_TOOL).value(stroke.tool.name)
        writer.name(KEY_STROKE_WIDTH).value(stroke.width.toDouble())
        writer.name(KEY_STROKE_OPACITY).value(stroke.opacity.toDouble())
        writer.name(KEY_STROKE_COLOR_ARGB).value(stroke.colorArgb)
        writer.name(KEY_STROKE_COORDINATE_SPACE).value(stroke.coordinateSpace.name)
        writer.name(KEY_STROKE_POINTS).beginArray()
        stroke.points.forEach { point ->
            writer.beginObject()
            writer.name(KEY_POINT_X).value(point.x.toDouble())
            writer.name(KEY_POINT_Y).value(point.y.toDouble())
            writer.name(KEY_POINT_PRESSURE).value(point.pressure.toDouble())
            writer.name(KEY_POINT_TIMESTAMP_NANOS).value(point.timestampNanos)
            writer.endObject()
        }
        writer.endArray()
        writer.endObject()
    }

    private val preferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun save(state: PersistedWorkspaceState) {
        saveInternal(state, updateActiveSnapshot = true)
    }

    /**
     * Writes a project's and document's snapshots without changing the active
     * workspace. Used by importers that must not switch or overwrite active work.
     */
    fun saveProjectSnapshot(state: PersistedWorkspaceState) {
        saveInternal(state, updateActiveSnapshot = false)
    }

    private fun saveInternal(
        state: PersistedWorkspaceState,
        updateActiveSnapshot: Boolean,
        importedNamedWorkspaceId: String? = null
    ) {
        val documentKey = documentStateKey(
            state.projectId,
            state.documentId
        )

        val editor = preferences.edit()
        if (importedNamedWorkspaceId == null) {
            // Standard save: serialize full workspace using streaming
            val encoded = serializeWorkspaceToBase64(state)

            editor.putString(
                PROJECT_STATE_KEY_PREFIX + state.projectId.value,
                encoded
            ).putString(documentKey, encoded)
            if (updateActiveSnapshot) {
                editor.putString(STATE_KEY, encoded)
            }
        } else {
            require(listNamedWorkspaces(state.projectId).any {
                it.id == importedNamedWorkspaceId
            }) { "Unknown imported named workspace ID" }

            // Imported LiquidText ink can contain hundreds of thousands of points.
            // Keep the shared workspace copy in the named-workspace store only;
            // persist a compact per-document record containing page ink but no
            // duplicated shared objects, connections, or workspace strokes.
            val sharedEncoded = serializeWorkspaceToBase64(
                state,
                includeObjects = true,
                includeConnections = true,
                includeStrokes = true,
                includeDocumentStrokes = false
            )
            val documentEncoded = serializeWorkspaceToBase64(
                state,
                includeObjects = false,
                includeConnections = false,
                includeStrokes = false,
                includeDocumentStrokes = true,
                cameraX = 0.0,
                cameraY = 0.0,
                zoom = 1.0
            )

            editor.putString(
                namedWorkspaceStateKey(state.projectId, importedNamedWorkspaceId),
                sharedEncoded
            ).putString(documentKey, documentEncoded)
                .putString(
                    ACTIVE_NAMED_WORKSPACE_PREFIX + state.projectId.value,
                    importedNamedWorkspaceId
                )
        }

        // Commit the shared and document representations atomically before a
        // project or document switch can proceed.
        check(editor.commit()) {
            "Unable to persist workspace snapshot for project " +
                "${state.projectId.value}, document ${state.documentId.value}"
        }
    }

    private fun namedWorkspaceStateKey(projectId: ProjectId, workspaceId: String): String =
        NAMED_WORKSPACE_STATE_PREFIX + projectId.value + "_" + workspaceId

    private fun namedWorkspaceCatalogKey(projectId: ProjectId): String =
        NAMED_WORKSPACE_CATALOG_PREFIX + projectId.value

    fun listNamedWorkspaces(projectId: ProjectId): List<PersistedNamedWorkspace> {
        val key = namedWorkspaceCatalogKey(projectId)
        val encoded = preferences.getString(key, null)
        val existing = if (encoded == null) emptyList() else runCatching {
            val array = JSONArray(encoded)
            (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                PersistedNamedWorkspace(
                    id = item.getString("id"),
                    name = item.getString("name"),
                    createdAt = item.optLong("createdAt", 0L)
                )
            }
        }.getOrElse { error ->
            throw IllegalStateException(
                "Named workspace catalog is malformed; existing data was preserved",
                error
            )
        }
        if (existing.isNotEmpty()) {
            // Recover a missing default-workspace snapshot from the legacy
            // project snapshot. Never overwrite an existing named snapshot.
            val defaultId = "default-${projectId.value}"
            val defaultWorkspace = existing.firstOrNull {
                it.id == defaultId
            }

            if (
                defaultWorkspace != null &&
                !preferences.contains(
                    namedWorkspaceStateKey(projectId, defaultWorkspace.id)
                )
            ) {
                val legacyState = load(projectId)

                if (legacyState != null) {
                    try {
                        saveNamedWorkspace(legacyState, defaultWorkspace.id)
                    } catch (error: Exception) {
                        throw IllegalStateException(
                            "Unable to recover Main Workspace from the " +
                                "legacy project snapshot; existing data " +
                                "was preserved",
                            error
                        )
                    }
                } else {
                    persistActiveNamedWorkspace(projectId, defaultWorkspace.id)
                }
            }

            return existing
        }

        val default = PersistedNamedWorkspace(
            id = "default-${projectId.value}",
            name = "Main Workspace",
            createdAt = System.currentTimeMillis()
        )
        saveNamedWorkspaceCatalog(projectId, listOf(default))

        // Migrate the existing project snapshot into its default named
        // workspace. Keep the legacy and per-document snapshots intact.
        val legacyState = load(projectId)
        if (legacyState != null) {
            try {
                saveNamedWorkspace(legacyState, default.id)
            } catch (error: Exception) {
                throw IllegalStateException(
                    "Unable to migrate the existing project into Main Workspace; " +
                        "the original snapshot has been preserved",
                    error
                )
            }
        } else {
            persistActiveNamedWorkspace(projectId, default.id)
        }

        return listOf(default)
    }

    private fun saveNamedWorkspaceCatalog(
        projectId: ProjectId,
        workspaces: List<PersistedNamedWorkspace>
    ) {
        val array = JSONArray()
        workspaces.forEach { workspace ->
            array.put(JSONObject()
                .put("id", workspace.id)
                .put("name", workspace.name)
                .put("createdAt", workspace.createdAt))
        }
        check(preferences.edit().putString(
            namedWorkspaceCatalogKey(projectId), array.toString()
        ).commit()) { "Unable to save named workspace catalog" }
    }

    fun createNamedWorkspace(projectId: ProjectId, name: String): PersistedNamedWorkspace {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Workspace name cannot be empty" }
        val current = listNamedWorkspaces(projectId)
        require(current.none { it.name.equals(cleanName, ignoreCase = true) }) {
            "A workspace with that name already exists"
        }
        val created = PersistedNamedWorkspace(
            id = java.util.UUID.randomUUID().toString(),
            name = cleanName,
            createdAt = System.currentTimeMillis()
        )
        saveNamedWorkspaceCatalog(projectId, current + created)
        return created
    }

    fun activeNamedWorkspaceId(projectId: ProjectId): String {
        val workspaces = listNamedWorkspaces(projectId)
        val key = ACTIVE_NAMED_WORKSPACE_PREFIX + projectId.value
        val stored = preferences.getString(key, null)
        return workspaces.firstOrNull { it.id == stored }?.id ?: workspaces.first().id
    }

    fun setActiveNamedWorkspace(projectId: ProjectId, workspaceId: String) {
        require(listNamedWorkspaces(projectId).any { it.id == workspaceId }) {
            "Unknown workspace ID"
        }
        persistActiveNamedWorkspace(projectId, workspaceId)
    }

    /**
     * Writes the active workspace ID without reading the catalog.
     *
     * This method is deliberately non-recursive because it is also used
     * during named-workspace catalog initialization and migration.
     */
    private fun persistActiveNamedWorkspace(
        projectId: ProjectId,
        workspaceId: String
    ) {
        check(preferences.edit().putString(
            ACTIVE_NAMED_WORKSPACE_PREFIX + projectId.value,
            workspaceId
        ).commit()) { "Unable to save active workspace" }
    }


    /**
     * Persists an imported LiquidText project without triplicating its large shared
     * ink collection into legacy project and document snapshots. Shared workspace
     * content is stored once in the named-workspace record; document-specific ink
     * remains in the per-document record.
     */
    fun saveImportedNamedWorkspace(
        state: PersistedWorkspaceState,
        workspaceId: String
    ) {
        saveInternal(
            state = state,
            updateActiveSnapshot = false,
            importedNamedWorkspaceId = workspaceId
        )
    }

    fun saveNamedWorkspace(state: PersistedWorkspaceState, workspaceId: String) {
        // Save the legacy and per-document snapshots first so existing installs
        // remain recoverable. The named snapshot intentionally excludes page ink.
        save(state)
        // Serialize without document strokes for the named workspace
        val encoded = serializeWorkspaceToBase64(
            state,
            includeDocumentStrokes = false
        )
        check(preferences.edit().putString(
            namedWorkspaceStateKey(state.projectId, workspaceId), encoded
        ).commit()) { "Unable to save named workspace snapshot" }
        setActiveNamedWorkspace(state.projectId, workspaceId)
    }

    fun loadNamedWorkspace(
        projectId: ProjectId,
        workspaceId: String
    ): PersistedWorkspaceState? {
        val encoded = preferences.getString(
            namedWorkspaceStateKey(projectId, workspaceId), null
        ) ?: return null
        return try {
            // Try new compressed format first
            deserializeWorkspaceFromBase64(encoded)
        } catch (e: Exception) {
            // Fall back to old JSON format
            runCatching { decode(JSONObject(encoded)) }.getOrNull()
        }?.takeIf { it.projectId == projectId }
            ?.copy(documentStrokes = emptyList())
    }

    fun load(): PersistedWorkspaceState? {
        val encoded = preferences.getString(STATE_KEY, null) ?: return null

        return try {
            // Try new compressed format first
            deserializeWorkspaceFromBase64(encoded)
        } catch (e: Exception) {
            // Fall back to old JSON format
            runCatching { decode(JSONObject(encoded)) }.getOrNull()
        }
    }

    /**
     * Loads one project's last saved snapshot. The legacy active snapshot
     * is adopted only when its project ID matches the requested project.
     * Invalid project snapshots are not overwritten automatically.
     */
    fun load(projectId: ProjectId): PersistedWorkspaceState? {
        val projectKey =
            PROJECT_STATE_KEY_PREFIX + projectId.value

        val projectEncoded =
            preferences.getString(projectKey, null)

        if (projectEncoded != null) {
            val decoded = try {
                // Try new compressed format first
                deserializeWorkspaceFromBase64(projectEncoded)
            } catch (e: Exception) {
                // Fall back to old JSON format
                runCatching { decode(JSONObject(projectEncoded)) }.getOrNull()
            }

            return decoded?.takeIf {
                it.projectId == projectId
            }
        }

        val legacyState = load() ?: return null
        if (legacyState.projectId != projectId) return null

        // Migrate the matching legacy snapshot without deleting it.
        save(legacyState)
        return legacyState
    }

    /**
     * Loads a specific document's workspace without accidentally restoring
     * another PDF from the same project.
     *
     * Older installations may have only the active or project-level
     * snapshot. Those snapshots are adopted only when both IDs match.
     */
    fun load(
        projectId: ProjectId,
        documentId: DocumentId
    ): PersistedWorkspaceState? {
        val encoded = preferences.getString(
            documentStateKey(projectId, documentId),
            null
        )

        if (encoded != null) {
            val decoded = try {
                // Try new compressed format first
                deserializeWorkspaceFromBase64(encoded)
            } catch (e: Exception) {
                // Fall back to old JSON format
                runCatching { decode(JSONObject(encoded)) }.getOrNull()
            }

            return decoded?.takeIf {
                it.projectId == projectId &&
                    it.documentId == documentId
            }
        }

        val projectSnapshot = preferences.getString(
            PROJECT_STATE_KEY_PREFIX + projectId.value,
            null
        )

        val matchingProjectState = projectSnapshot?.let {
            try {
                // Try new compressed format first
                deserializeWorkspaceFromBase64(it)
            } catch (e: Exception) {
                // Fall back to old JSON format
                runCatching { decode(JSONObject(it)) }.getOrNull()
            }
        }?.takeIf {
            it.projectId == projectId &&
                it.documentId == documentId
        }

        if (matchingProjectState != null) {
            save(matchingProjectState)
            return matchingProjectState
        }

        val activeState = load() ?: return null
        if (
            activeState.projectId != projectId ||
            activeState.documentId != documentId
        ) {
            return null
        }

        // Preserve the legacy active state while creating its new
        // document-specific copy.
        save(activeState)
        return activeState
    }

    private fun documentStateKey(
        projectId: ProjectId,
        documentId: DocumentId
    ): String =
        PROJECT_DOCUMENT_STATE_KEY_PREFIX +
            projectId.value + "_" + documentId.value

    fun clear() {
        // This only clears the legacy active pointer. Per-project and
        // per-document snapshots must remain intact.
        check(
            preferences.edit()
                .remove(STATE_KEY)
                .commit()
        ) {
            "Unable to clear the active workspace pointer"
        }
    }

    /**
     * Exports every key/value pair in this persistence store as strings,
     * suitable for bundling into a .dw backup archive.
     */
    fun exportEntries(): Map<String, String> {
        return preferences.all.entries.associate {
            it.key to (it.value?.toString() ?: "")
        }
    }

    /**
     * Replaces every entry in this persistence store with the given entries.
     * Returns false if the durable write fails.
     */
    fun importEntries(entries: Map<String, String>): Boolean {
        return preferences.edit().apply {
            clear()
            entries.forEach { (key, value) -> putString(key, value) }
        }.commit()
    }

    private fun decode(root: JSONObject): PersistedWorkspaceState {
        val version = root.optInt(KEY_VERSION, -1)

        require(
            version == 1 ||
                version == 2 ||
                version == 3 ||
                version == 4 ||
                version == 5 ||
                version == 6 ||
                version == 7 ||
                version == VERSION
        ) {
            "Unsupported workspace persistence version: $version"
        }

        val projectId = ProjectId(root.getString(KEY_PROJECT_ID))
        val documentId = DocumentId(root.getString(KEY_DOCUMENT_ID))

        val objectsJson = root.optJSONArray(KEY_OBJECTS) ?: JSONArray()
        val objects = ArrayList<PersistedWorkspaceObject>(objectsJson.length())

        for (index in 0 until objectsJson.length()) {
            val objectJson = objectsJson.getJSONObject(index)

            val objectId = WorkspaceObjectId(
                objectJson.getString(KEY_OBJECT_ID)
            )

            val objectProjectId = ProjectId(
                objectJson.optString(
                    KEY_OBJECT_PROJECT_ID,
                    projectId.value
                )
            )

            val bounds = WorkspaceBounds(
                x = objectJson.getDouble(KEY_X),
                y = objectJson.getDouble(KEY_Y),
                width = objectJson.getDouble(KEY_WIDTH),
                height = objectJson.getDouble(KEY_HEIGHT)
            )

            val type =
                if (version >= 6) {
                    WorkspaceObjectType.valueOf(
                        objectJson.getString(KEY_OBJECT_TYPE)
                    )
                } else {
                    WorkspaceObjectType.EXCERPT
                }

            val anchor =
                if (objectJson.has(KEY_ANCHOR)) {
                    decodeAnchor(
                        objectJson.getJSONObject(KEY_ANCHOR),
                        documentId
                    )
                } else {
                    null
                }

            val selectedText =
                if (objectJson.has(KEY_SELECTED_TEXT)) {
                    objectJson.getString(KEY_SELECTED_TEXT)
                } else {
                    null
                }

            val noteText =
                if (version >= 6 && objectJson.has(KEY_NOTE_TEXT)) {
                    objectJson.getString(KEY_NOTE_TEXT)
                } else {
                    null
                }

            val linkedExcerptId =
                if (version >= 6 && objectJson.has(KEY_LINKED_EXCERPT_ID)) {
                    WorkspaceObjectId(
                        objectJson.getString(KEY_LINKED_EXCERPT_ID)
                    )
                } else {
                    null
                }

            require(type != WorkspaceObjectType.EXCERPT || (selectedText?.isNotBlank() == true && anchor != null)) {
                "Persisted excerpt is missing its source data"
            }

            require(type != WorkspaceObjectType.NOTE || noteText?.isNotBlank() == true) {
                "Persisted note is missing its text"
            }

            // Tags and color tag (backward compatible)
            val tags = if (objectJson.has(KEY_TAGS)) {
                val tagsArray = objectJson.getJSONArray(KEY_TAGS)
                (0 until tagsArray.length()).map { tagsArray.getString(it) }
            } else emptyList<String>()
            val colorTag = objectJson.optInt(KEY_COLOR_TAG, 0xFF4285F4.toInt())

            objects += PersistedWorkspaceObject(
                objectId = objectId,
                projectId = objectProjectId,
                bounds = bounds,
                zIndex = objectJson.getLong(KEY_Z_INDEX),
                type = type,
                selectedText = selectedText,
                sourceAnchor = anchor,
                noteText = noteText,
                linkedExcerptId = linkedExcerptId,
                tags = tags,
                colorTag = colorTag
            )
        }

        val connections = ArrayList<PersistedWorkspaceConnection>()

        if (version >= 2) {
            val connectionsJson =
                root.optJSONArray(KEY_CONNECTIONS) ?: JSONArray()

            for (index in 0 until connectionsJson.length()) {
                val connectionJson =
                    connectionsJson.getJSONObject(index)

                val type =
                    ConnectionType.valueOf(
                        connectionJson.getString(
                            KEY_CONNECTION_TYPE
                        )
                    )

                fun readEndpoint(
                    prefix: String
                ): WorkspaceConnectionEndpoint {
                    val endpointType =
                        connectionJson.getString(
                            if (prefix == "from")
                                KEY_CONNECTION_FROM_TYPE
                            else
                                KEY_CONNECTION_TO_TYPE
                        )

                    return when (endpointType) {
                        "DOCUMENT_SOURCE" -> {
                            val connectionDocumentId =
                                DocumentId(
                                    connectionJson.getString(
                                        if (prefix == "from")
                                            KEY_CONNECTION_FROM_DOCUMENT_ID
                                        else
                                            KEY_CONNECTION_TO_DOCUMENT_ID
                                    )
                                )

                            require(
                                connectionDocumentId == documentId
                            ) {
                                "Connection document does not match active document"
                            }

                            WorkspaceConnectionEndpoint.DocumentSource(
                                documentId = connectionDocumentId,
                                sourceAnchor =
                                    decodeAnchor(
                                        connectionJson.getJSONObject(
                                            if (prefix == "from")
                                                KEY_CONNECTION_FROM_ANCHOR
                                            else
                                                KEY_CONNECTION_TO_ANCHOR
                                        ),
                                        connectionDocumentId
                                    )
                            )
                        }

                        "WORKSPACE_OBJECT" -> {
                            WorkspaceConnectionEndpoint.WorkspaceObject(
                                objectId =
                                    WorkspaceObjectId(
                                        connectionJson.getString(
                                            if (prefix == "from")
                                                KEY_CONNECTION_FROM_OBJECT_ID_V7
                                            else
                                                KEY_CONNECTION_TO_OBJECT_ID
                                        )
                                    )
                            )
                        }

                        "WORKSPACE_INK" -> {
                            WorkspaceConnectionEndpoint.WorkspaceInk(
                                strokeId =
                                    StrokeId(
                                        connectionJson.getString(
                                            if (prefix == "from")
                                                KEY_CONNECTION_FROM_STROKE_ID
                                            else
                                                KEY_CONNECTION_TO_STROKE_ID
                                        )
                                    ),
                                pointIndex =
                                    connectionJson.optInt(
                                        if (prefix == "from")
                                            KEY_CONNECTION_FROM_POINT_INDEX
                                        else
                                            KEY_CONNECTION_TO_POINT_INDEX,
                                        -1
                                    )
                            )
                        }

                        "WORKSPACE_POINT" -> {
                            WorkspaceConnectionEndpoint.WorkspacePoint(
                                x =
                                    connectionJson.optDouble(
                                        if (prefix == "from")
                                            KEY_CONNECTION_FROM_POINT_X
                                        else
                                            KEY_CONNECTION_TO_POINT_X,
                                        0.0
                                    ).toFloat(),
                                y =
                                    connectionJson.optDouble(
                                        if (prefix == "from")
                                            KEY_CONNECTION_FROM_POINT_Y
                                        else
                                            KEY_CONNECTION_TO_POINT_Y,
                                        0.0
                                    ).toFloat()
                            )
                        }

                        else -> {
                            error(
                                "Unsupported connection endpoint type: $endpointType"
                            )
                        }
                    }
                }

                val from: WorkspaceConnectionEndpoint
                val to: WorkspaceConnectionEndpoint

                if (version >= 7) {
                    from = readEndpoint("from")
                    to = readEndpoint("to")
                } else {
                    val legacyFrom =
                        WorkspaceObjectId(
                            connectionJson.getString(
                                KEY_CONNECTION_FROM_OBJECT_ID
                            )
                        )

                    from =
                        WorkspaceConnectionEndpoint.WorkspaceObject(
                            objectId = legacyFrom
                        )

                    val legacyTarget =
                        if (version >= 4) {
                            when (
                                connectionJson.getString(
                                    KEY_CONNECTION_TARGET_TYPE
                                )
                            ) {
                                "DOCUMENT_SOURCE" -> {
                                    val connectionDocumentId =
                                        DocumentId(
                                            connectionJson.getString(
                                                KEY_CONNECTION_DOCUMENT_ID
                                            )
                                        )

                                    require(
                                        connectionDocumentId == documentId
                                    ) {
                                        "Connection document does not match active document"
                                    }

                                    WorkspaceConnectionEndpoint.DocumentSource(
                                        documentId =
                                            connectionDocumentId,
                                        sourceAnchor =
                                            decodeAnchor(
                                                connectionJson.getJSONObject(
                                                    KEY_CONNECTION_ANCHOR
                                                ),
                                                connectionDocumentId
                                            )
                                    )
                                }

                                "WORKSPACE_OBJECT" -> {
                                    WorkspaceConnectionEndpoint.WorkspaceObject(
                                        objectId =
                                            WorkspaceObjectId(
                                                connectionJson.getString(
                                                    KEY_CONNECTION_TARGET_OBJECT_ID
                                                )
                                            )
                                    )
                                }

                                else -> {
                                    error(
                                        "Unsupported legacy connection target type"
                                    )
                                }
                            }
                        } else {
                            val connectionDocumentId =
                                DocumentId(
                                    connectionJson.getString(
                                        KEY_CONNECTION_DOCUMENT_ID
                                    )
                                )

                            require(
                                connectionDocumentId == documentId
                            ) {
                                "Connection document does not match active document"
                            }

                            WorkspaceConnectionEndpoint.DocumentSource(
                                documentId =
                                    connectionDocumentId,
                                sourceAnchor =
                                    decodeAnchor(
                                        connectionJson.getJSONObject(
                                            KEY_CONNECTION_ANCHOR
                                        ),
                                        connectionDocumentId
                                    )
                            )
                        }

                    to = legacyTarget
                }

                connections += PersistedWorkspaceConnection(
                    id =
                        ConnectionId(
                            connectionJson.getString(
                                KEY_CONNECTION_ID
                            )
                        ),
                    projectId =
                        ProjectId(
                            connectionJson.getString(
                                KEY_CONNECTION_PROJECT_ID
                            )
                        ),
                    from = from,
                    to = to,
                    type = type
                )
            }
        }

        val strokes =
            ArrayList<PersistedWorkspaceStroke>()

        if (version >= 3) {
            val strokesJson =
                root.optJSONArray(KEY_STROKES) ?: JSONArray()

            for (index in 0 until strokesJson.length()) {
                val strokeJson =
                    strokesJson.getJSONObject(index)

                val coordinateSpace =
                    AnnotationSpace.valueOf(
                        strokeJson.getString(
                            KEY_STROKE_COORDINATE_SPACE
                        )
                    )

                require(
                    coordinateSpace ==
                        AnnotationSpace.WORKSPACE
                ) {
                    "Unsupported persisted stroke coordinate space"
                }

                val pointsJson =
                    strokeJson.optJSONArray(
                        KEY_STROKE_POINTS
                    ) ?: JSONArray()

                val points =
                    ArrayList<StrokePoint>(
                        pointsJson.length()
                    )

                for (pointIndex in 0 until pointsJson.length()) {
                    val pointJson =
                        pointsJson.getJSONObject(pointIndex)

                    points += StrokePoint(
                        x =
                            pointJson
                                .getDouble(KEY_POINT_X)
                                .toFloat(),
                        y =
                            pointJson
                                .getDouble(KEY_POINT_Y)
                                .toFloat(),
                        pressure =
                            pointJson
                                .getDouble(
                                    KEY_POINT_PRESSURE
                                )
                                .toFloat(),
                        timestampNanos =
                            pointJson.getLong(
                                KEY_POINT_TIMESTAMP_NANOS
                            )
                    )
                }

                strokes += PersistedWorkspaceStroke(
                    id = StrokeId(
                        strokeJson.getString(
                            KEY_STROKE_ID
                        )
                    ),
                    points = points,
                    tool = InkTool.valueOf(
                        strokeJson.getString(
                            KEY_STROKE_TOOL
                        )
                    ),
                    width =
                        strokeJson
                            .getDouble(KEY_STROKE_WIDTH)
                            .toFloat(),
                    opacity =
                        strokeJson
                            .getDouble(KEY_STROKE_OPACITY)
                            .toFloat(),
                    colorArgb =
                        strokeJson.getInt(
                            KEY_STROKE_COLOR_ARGB
                        ),
                    coordinateSpace =
                        coordinateSpace
                )
            }
        }

        val documentStrokes =
            ArrayList<PersistedDocumentStroke>()

        if (version >= 5) {
            val documentStrokesJson =
                root.optJSONArray(
                    KEY_DOCUMENT_STROKES
                ) ?: JSONArray()

            for (index in 0 until documentStrokesJson.length()) {
                val strokeJson =
                    documentStrokesJson.getJSONObject(index)

                val pageIndex =
                    strokeJson.getInt(
                        KEY_STROKE_PAGE_INDEX
                    )

                require(pageIndex >= 0) {
                    "Persisted document stroke page index is invalid"
                }

                val coordinateSpace =
                    AnnotationSpace.valueOf(
                        strokeJson.getString(
                            KEY_STROKE_COORDINATE_SPACE
                        )
                    )

                require(
                    coordinateSpace ==
                        AnnotationSpace.DOCUMENT
                ) {
                    "Persisted document stroke is not document-space"
                }

                val pointsJson =
                    strokeJson.optJSONArray(
                        KEY_STROKE_POINTS
                    ) ?: JSONArray()

                val points =
                    ArrayList<StrokePoint>(
                        pointsJson.length()
                    )

                for (pointIndex in 0 until pointsJson.length()) {
                    val pointJson =
                        pointsJson.getJSONObject(pointIndex)

                    points += StrokePoint(
                        x =
                            pointJson
                                .getDouble(KEY_POINT_X)
                                .toFloat(),
                        y =
                            pointJson
                                .getDouble(KEY_POINT_Y)
                                .toFloat(),
                        pressure =
                            pointJson
                                .getDouble(
                                    KEY_POINT_PRESSURE
                                )
                                .toFloat(),
                        timestampNanos =
                            pointJson.getLong(
                                KEY_POINT_TIMESTAMP_NANOS
                            )
                    )
                }

                documentStrokes +=
                    PersistedDocumentStroke(
                        pageIndex = pageIndex,
                        id =
                            StrokeId(
                                strokeJson.getString(
                                    KEY_STROKE_ID
                                )
                            ),
                        points = points,
                        tool =
                            InkTool.valueOf(
                                strokeJson.getString(
                                    KEY_STROKE_TOOL
                                )
                            ),
                        width =
                            strokeJson
                                .getDouble(
                                    KEY_STROKE_WIDTH
                                )
                                .toFloat(),
                        opacity =
                            strokeJson
                                .getDouble(
                                    KEY_STROKE_OPACITY
                                )
                                .toFloat(),
                        colorArgb =
                            strokeJson.getInt(
                                KEY_STROKE_COLOR_ARGB
                            ),
                        coordinateSpace =
                            coordinateSpace
                    )
            }
        }

        return PersistedWorkspaceState(
            projectId = projectId,
            documentId = documentId,
            sourceUri = root.getString(KEY_SOURCE_URI),
            displayName = root.getString(KEY_DISPLAY_NAME),
            cameraX = root.getDouble(KEY_CAMERA_X),
            cameraY = root.getDouble(KEY_CAMERA_Y),
            zoom = root.getDouble(KEY_ZOOM),
            objects = objects,
            connections = connections,
            strokes = strokes,
            documentStrokes = documentStrokes
        )
    }

    private fun encodeAnchor(anchor: SourceAnchor): JSONObject {
        val json = JSONObject()

        json.put(KEY_DOCUMENT_ID, anchor.documentId.value)
        json.put(KEY_PAGE_INDEX, anchor.pageIndex)
        json.put(KEY_START_CHARACTER, anchor.range.startCharacter)
        json.put(KEY_END_CHARACTER, anchor.range.endCharacter)
        json.put(KEY_ANCHOR_TEXT, anchor.selectedText)
        json.put(KEY_CONTEXT_BEFORE, anchor.contextBefore)
        json.put(KEY_CONTEXT_AFTER, anchor.contextAfter)
        json.put(KEY_TEXT_FINGERPRINT, anchor.textFingerprint)

        val rectangles = JSONArray()

        anchor.rectangles.forEach { rect ->
            rectangles.put(
                JSONObject()
                    .put(KEY_RECT_LEFT, rect.left)
                    .put(KEY_RECT_TOP, rect.top)
                    .put(KEY_RECT_RIGHT, rect.right)
                    .put(KEY_RECT_BOTTOM, rect.bottom)
            )
        }

        json.put(KEY_RECTANGLES, rectangles)

        return json
    }

    private fun decodeAnchor(
        json: JSONObject,
        expectedDocumentId: DocumentId
    ): SourceAnchor {
        val anchorDocumentId = DocumentId(
            json.optString(
                KEY_DOCUMENT_ID,
                expectedDocumentId.value
            )
        )

        require(anchorDocumentId == expectedDocumentId) {
            "Source anchor document does not match persisted document"
        }

        val rectanglesJson =
            json.optJSONArray(KEY_RECTANGLES) ?: JSONArray()

        val rectangles = ArrayList<TextRect>(rectanglesJson.length())

        for (index in 0 until rectanglesJson.length()) {
            val rect = rectanglesJson.getJSONObject(index)

            rectangles += TextRect(
                left = rect.getDouble(KEY_RECT_LEFT),
                top = rect.getDouble(KEY_RECT_TOP),
                right = rect.getDouble(KEY_RECT_RIGHT),
                bottom = rect.getDouble(KEY_RECT_BOTTOM)
            )
        }

        return SourceAnchor(
            documentId = expectedDocumentId,
            pageIndex = json.getInt(KEY_PAGE_INDEX),
            range = TextRange(
                startCharacter = json.getInt(KEY_START_CHARACTER),
                endCharacter = json.getInt(KEY_END_CHARACTER)
            ),
            selectedText = json.getString(KEY_ANCHOR_TEXT),
            rectangles = rectangles,
            contextBefore = json.optString(KEY_CONTEXT_BEFORE, ""),
            contextAfter = json.optString(KEY_CONTEXT_AFTER, ""),
            textFingerprint = json.optString(KEY_TEXT_FINGERPRINT, "")
        )
    }
}
