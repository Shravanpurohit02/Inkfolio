package com.smartnotes.documentworkspace.importer

import android.graphics.PointF
import android.util.Base64
import com.smartnotes.core.model.AnnotationSpace
import com.smartnotes.core.model.ConnectionId
import com.smartnotes.core.model.ConnectionType
import com.smartnotes.core.model.DocumentId
import com.smartnotes.core.model.InkTool
import com.smartnotes.core.model.ProjectId
import com.smartnotes.core.model.SourceAnchor
import com.smartnotes.core.model.StrokeId
import com.smartnotes.core.model.StrokePoint
import com.smartnotes.core.model.TextRange
import com.smartnotes.core.model.TextRect
import com.smartnotes.core.model.WorkspaceConnectionEndpoint
import com.smartnotes.core.model.WorkspaceObjectId
import com.smartnotes.documentworkspace.persistence.PersistedWorkspaceConnection
import com.smartnotes.documentworkspace.persistence.PersistedWorkspaceState
import com.smartnotes.documentworkspace.persistence.PersistedWorkspaceStroke
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charsets
import java.util.UUID

/**
 * Converts LiquidText workspace-page ink into the native shared-workspace model.
 *
 * Verified against the supplied Jubilant Foodworks Suit archive:
 * - InkStroke field 4 is an ordered sequence of (x, y) Float64 pairs.
 * - Workspace PageConfiguration field 2 stores (height, width), not (width, height).
 *   The supplied page is therefore 850 x 1400, portrait.
 * - Raw stroke colour 0xFF0000FF is rendered red by LiquidText's preview. Its
 *   channel order is therefore converted from source ABGR to Android ARGB.
 * - Workspace points are already in page coordinates. No ViewState transform is
 *   applied; the native camera starts at (0, 0, 1) so the complete page is visible.
 *
 * LiquidText's source pressure, per-point time, and exact brush width are not
 *   exposed by the validated fields. The importer uses the native pen profile
 *   (pressure 1, width 3, opacity 1) and a neutral timestamp of zero. This is an
 *   explicit rendering fallback, not a claim of pixel-identical brush dynamics.
 */
internal object LtprojNativeWorkspaceRestorer {

    data class Result(
        val restoredStrokeCount: Int,
        val restoredPointCount: Int,
        val pageWidth: Double,
        val pageHeight: Double,
        val warning: String? = null
    )

    private const val WORKSPACE_COORDINATES = "WORKSPACE_COORDINATES"
    private const val NATIVE_PEN_WIDTH = 3f
    private const val NATIVE_PEN_OPACITY = 1f
    private const val DEFAULT_PRESSURE = 1f
    private const val MAX_STROKES = 100_000
    private const val MAX_POINTS = 500_000
    private const val PAGE_BOUNDS_TOLERANCE = 1.0

    @Throws(IOException::class)
    fun restoreWorkspaceInk(
        annotationManifest: File,
        projectId: ProjectId,
        documentId: DocumentId,
        sourceUri: String,
        displayName: String
    ): Pair<PersistedWorkspaceState, Result> {
        if (!annotationManifest.isFile) {
            throw IOException("LiquidText annotation sidecar does not exist.")
        }
        val root = try {
            JSONObject(annotationManifest.readText(Charsets.UTF_8))
        } catch (error: Exception) {
            throw IOException("LiquidText annotation sidecar is invalid JSON.", error)
        }

        // Parse all entities from Entities.json
        val entities = parseEntities(root)

        val records = root.optJSONArray("inkStrokes")
            ?: throw IOException("LiquidText annotation sidecar has no inkStrokes array.")
        val workspacePageIds = buildSet {
            val sourcePages = root.optJSONObject("sourceEntities")
                ?.optJSONArray("WorkspacePages")
                ?: throw IOException("LiquidText sidecar has no WorkspacePages metadata.")
            for (pageIndex in 0 until sourcePages.length()) {
                sourcePages.optJSONObject(pageIndex)
                    ?.optString("Id")
                    ?.takeIf { it.isNotBlank() }
                    ?.let(::add)
            }
        }
        val attachedPageIds = (0 until records.length()).mapNotNull { index ->
            records.optJSONObject(index)?.takeIf {
                it.optString("coordinateSpace") == WORKSPACE_COORDINATES
            }?.optString("attachedToId")?.takeIf { it.isNotBlank() }
        }.toSet()
        if (attachedPageIds.size != 1 || !workspacePageIds.containsAll(attachedPageIds)) {
            throw IOException(
                "Native restoration currently requires workspace ink attached to exactly one " +
                    "known LiquidText workspace page. The original archive remains preserved."
            )
        }
        val workspacePageId = attachedPageIds.single()
        val dimensions = readWorkspacePageDimensions(root, workspacePageId)
        val strokes = ArrayList<PersistedWorkspaceStroke>()
        var totalPoints = 0

        for (index in 0 until records.length()) {
            val record = records.optJSONObject(index) ?: continue
            if (record.optString("coordinateSpace") != WORKSPACE_COORDINATES) continue
            val pointsJson = record.optJSONArray("points") ?: continue
            if (pointsJson.length() == 0) continue
            if (strokes.size >= MAX_STROKES || totalPoints > MAX_POINTS - pointsJson.length()) {
                throw IOException("LiquidText workspace ink exceeds the native import safety limits.")
            }

            val points = ArrayList<StrokePoint>(pointsJson.length())
            for (pointIndex in 0 until pointsJson.length()) {
                val point = pointsJson.optJSONObject(pointIndex)
                    ?: throw IOException("Invalid point in LiquidText stroke $index.")
                val x = point.optDouble("x", Double.NaN)
                val y = point.optDouble("y", Double.NaN)
                if (!x.isFinite() || !y.isFinite()) {
                    throw IOException("Non-finite coordinate in LiquidText stroke $index.")
                }
                if (
                    x < -PAGE_BOUNDS_TOLERANCE ||
                    y < -PAGE_BOUNDS_TOLERANCE ||
                    x > dimensions.first + PAGE_BOUNDS_TOLERANCE ||
                    y > dimensions.second + PAGE_BOUNDS_TOLERANCE
                ) {
                    throw IOException(
                        "LiquidText workspace point ($x, $y) is outside the verified " +
                            "${dimensions.first} x ${dimensions.second} page bounds. " +
                            "Native restoration was cancelled; the source archive is preserved."
                    )
                }
                val xFloat = x.toFloat()
                val yFloat = y.toFloat()
                if (!xFloat.isFinite() || !yFloat.isFinite()) {
                    throw IOException("LiquidText coordinate cannot be represented by the native stroke model.")
                }
                points += StrokePoint(
                    x = xFloat,
                    y = yFloat,
                    pressure = DEFAULT_PRESSURE,
                    timestampNanos = 0L
                )
            }

            val sourceColor = when {
                !record.isNull("sourceColorPacked") ->
                    sourceAbgrToAndroidArgb(record.getInt("sourceColorPacked"))
                !record.isNull("colorArgb") && root.optInt("formatVersion", 2) < 3 ->
                    sourceAbgrToAndroidArgb(record.getInt("colorArgb"))
                !record.isNull("colorArgb") -> record.getInt("colorArgb")
                else -> throw IOException("LiquidText stroke $index has no decodable colour.")
            }
            strokes += PersistedWorkspaceStroke(
                id = StrokeId.new(),
                points = points,
                tool = InkTool.PEN,
                width = NATIVE_PEN_WIDTH,
                opacity = NATIVE_PEN_OPACITY,
                colorArgb = sourceColor,
                coordinateSpace = AnnotationSpace.WORKSPACE
            )
            totalPoints += points.size
        }

        if (strokes.isEmpty()) {
            throw IOException("No workspace-coordinate LiquidText strokes were available to restore.")
        }

        // Build entity map for cross-referencing
        val entityMap = buildEntityMap(root)

        // Parse all connections including InkLinks and LinkEndpoints
        val connections = readWorkspaceConnections(root, projectId, entityMap)

        // Parse InkSubArchives for additional strokes
        val subArchiveStrokes = parseInkSubArchives(root, projectId)
        strokes.addAll(subArchiveStrokes)

        // Parse InkLinks from Entities.json
        val inkLinkConnections = parseInkLinks(root, projectId)
        val inkLinkStrokes = parseInkLinkStrokes(root, projectId)
        strokes.addAll(inkLinkStrokes)
        val inkLinkConnections = parseInkLinkConnections(root, projectId)
        connections.addAll(inkLinkConnections)

        // Parse LinkEndpoints from Entities.json
        val linkEndpointConnections = parseLinkEndpoints(root, projectId)
        connections.addAll(linkEndpointConnections)

        // Parse InkSubArchives for additional strokes
        val subArchiveStrokes = parseInkSubArchives(root, projectId)
        strokes.addAll(subArchiveStrokes)

        // Parse workspace objects (InkSurfaces, etc.)
        val workspaceObjects = parseWorkspaceObjects(root, projectId)

        // Parse workspace state (camera, zoom, etc.)
        val (cameraX, cameraY, zoom) = parseWorkspaceViewState(root)

        val state = PersistedWorkspaceState(
            projectId = projectId,
            documentId = documentId,
            sourceUri = sourceUri,
            displayName = displayName,
            cameraX = cameraX,
            cameraY = cameraY,
            zoom = zoom,
            objects = workspaceObjects,
            connections = connections,
            strokes = strokes,
            documentStrokes = emptyList()
        )
        return state to Result(
            restoredStrokeCount = strokes.size,
            restoredPointCount = totalPoints,
            pageWidth = dimensions.first,
            pageHeight = dimensions.second,
            warning = "Brush width, pressure and point timing use the documented native-pen fallback; original archive data remains preserved."
        )
    }

    private fun parseEntities(root: JSONObject): Map<String, JSONObject> {
        val entities = mutableMapOf<String, JSONObject>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson != null) {
            val inkSurfaces = entitiesJson.optJSONArray("InkSurfaces")
            val inkLinks = entitiesJson.optJSONArray("InkLinks")
            val linkEndpoints = entitiesJson.optJSONArray("LinkEndpoints")
            val inkSurfacesArray = entitiesJson.optJSONArray("InkSurfaces")
            val inkSubArchives = entitiesJson.optJSONArray("InkSubArchives")
            val workspacePages = entitiesJson.optJSONArray("WorkspacePages")
            val documents = entitiesJson.optJSONArray("Documents")
            val linkEndpointsArray = entitiesJson.optJSONArray("LinkEndpoints")
            val workspaces = entitiesJson.optJSONArray("Workspaces")
            val desktops = entitiesJson.optJSONArray("Desktops")
            val multiDocs = entitiesJson.optJSONArray("MultiDocs")

            listOf(inkSurfaces, inkLinks, linkEndpoints, inkSurfacesArray, inkSubArchives, workspacePages, documents, linkEndpointsArray, workspaces, desktops, multiDocs)
                .filterNotNull()
                .forEach { array ->
                    for (i in 0 until array.length()) {
                        val obj = array.optJSONObject(i)
                        if (obj != null) {
                            val id = obj.optString("Id") ?: obj.optString("ObjUID") ?: obj.optString("Id")
                            if (id.isNotBlank()) {
                                entities[id] = obj
                            }
                        }
                }
        }
        return entities
    }

    /**
     * Parses workspace objects (InkSurfaces, etc.) from Entities.json
     */
    private fun parseWorkspaceObjects(root: JSONObject, projectId: ProjectId): List<Any> {
        val objects = ArrayList<Any>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return objects

        // Parse InkSurfaces
        val inkSurfaces = entitiesJson.optJSONArray("InkSurfaces")
        if (inkSurfaces != null) {
            for (i in 0 until inkSurfaces.length()) {
                val surface = inkSurfaces.optJSONObject(i) ?: continue
                val id = surface.optString("Id") ?: surface.optString("ObjUID") ?: continue
                val attachedTo = surface.optString("AttachedTo") ?: continue
                val attachedToType = surface.optInt("AttachedToType", 1)
                val optionalPageIndex = surface.optInt("OptionalPageIndex", -1)
                // Store as a simple map for now
                objects.add(mapOf(
                    "type" to "INK_SURFACE",
                    "id" to id,
                    "attachedTo" to attachedTo,
                    "attachedToType" to attachedToType,
                    "pageIndex" to optionalPageIndex
                ))
            }
        }
        return objects
    }

    /**
     * Parses InkSubArchives and decodes base64 ink strokes
     */
    private fun parseInkSubArchives(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceStroke> {
        val strokes = ArrayList<PersistedWorkspaceStroke>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return strokes

        val inkSubArchives = entitiesJson.optJSONArray("InkSubArchives")
        if (inkSubArchives == null) return strokes

        var totalPoints = 0

        for (i in 0 until inkSubArchives.length()) {
            val archive = inkSubArchives.optJSONObject(i) ?: continue
            val inkStrokesBase64 = archive.optString("InkStrokes") ?: continue
            val parentSurface = archive.optString("ParentInkSurface") ?: continue

            try {
                val decoded = Base64.decode(inkStrokesBase64, Base64.DEFAULT)
                val json = String(decoded, Charsets.UTF_8)
                val strokesJson = JSONObject(json)

                // The sub-archive contains an array of strokes
                val strokesArray = strokesJson.optJSONArray("strokes") ?: continue

                for (i in 0 until strokesArray.length()) {
                    val strokeJson = strokesArray.optJSONObject(i) ?: continue
                    val pointsJson = strokeJson.optJSONArray("points") ?: continue

                    val points = ArrayList<StrokePoint>(pointsJson.length())
                    for (pointIndex in 0 until pointsJson.length()) {
                        val point = pointsJson.optJSONObject(pointIndex) ?: continue
                        val x = point.optDouble("x", Double.NaN)
                        val y = point.optDouble("y", Double.NaN)
                        if (!x.isFinite() || !y.isFinite()) continue
                        points += StrokePoint(
                            x = x.toFloat(),
                            y = y.toFloat(),
                            pressure = DEFAULT_PRESSURE,
                            timestampNanos = 0L
                        )
                    }

                    if (points.isNotEmpty()) {
                        strokes += PersistedWorkspaceStroke(
                            id = StrokeId.new(),
                            points = points,
                            tool = InkTool.PEN,
                            width = NATIVE_PEN_WIDTH,
                            opacity = NATIVE_PEN_OPACITY,
                            colorArgb = 0xFF0000FF.toInt(), // Default red color
                            coordinateSpace = AnnotationSpace.WORKSPACE
                        )
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("LtprojImporter", "Failed to parse InkSubArchive", e)
            }
        }

        return strokes
    }

    /**
     * Parses WorkspaceViewState from Desktops/Workspaces
     */
    private fun parseWorkspaceViewState(root: JSONObject): Triple<Double, Double, Double> {
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return Triple(0.0, 0.0, 0.5)

        // Try Desktops first
        val desktops = entitiesJson.optJSONArray("Desktops")
        if (desktops != null) {
            for (i in 0 until desktops.length()) {
                val desktop = desktops.optJSONObject(i) ?: continue
                val viewState = desktop.optString("ViewState")
                if (viewState.isNotBlank()) {
                    return decodeViewState(viewState)
                }
            }
        }

        // Try Workspaces
        val workspaces = entitiesJson.optJSONArray("Workspaces")
        if (workspaces != null) {
            for (i in 0 until workspaces.length()) {
                val workspace = workspaces.optJSONObject(i) ?: continue
                val viewState = workspace.optString("ViewState")
                if (viewState.isNotBlank()) {
                    return decodeViewState(viewState)
                }
            }
        }

        return Triple(0.0, 0.0, 0.5)
    }

    private fun decodeViewState(base64State: String): Triple<Double, Double, Double> {
        try {
            val bytes = Base64.decode(base64State, Base64.DEFAULT)
            val fields = readWireFields(bytes)

            var cameraX = 0.0
            var cameraY = 0.0
            var zoom = 0.5

            // ViewState fields vary by LiquidText version
            // Common fields: camera position (x, y), zoom
            for (field in fields) {
                when (field.number) {
                    1 -> { // Camera X
                        field.bytes?.let {
                            cameraX = ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).double
                        }
                    }
                    2 -> { // Camera Y
                        field.bytes?.let {
                            cameraY = ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).double
                        }
                    }
                    3 -> { // Zoom
                        field.bytes?.let {
                            zoom = ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).double
                        }
                    }
                }
            }

            return Triple(cameraX, cameraY, zoom)
        } catch (e: Exception) {
            android.util.Log.w("LtprojImporter", "Failed to decode ViewState", e)
            return Triple(0.0, 0.0, 0.5)
        }
    }

    /**
     * Parses InkLinks from Entities.json and creates connections
     */
    private fun parseInkLinks(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return connections

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return connections

        // Build a map of all objects by UID for reference
        val objectMap = mutableMapOf<String, JSONObject>()

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val id = link.optString("Id") ?: link.optString("ObjUID") ?: continue
            val end1 = link.optString("End1") ?: continue
            val end2 = link.optString("End2") ?: continue
            val inkStrokeList = link.optString("InkStrokeList") ?: ""
            val inSurface = link.optString("InSurface") ?: ""

            val from = readLtprojEndpointFromInkLink(end1, projectId)
            val to = readLtprojEndpointFromInkLink(end2, projectId)

            if (from != null && to != null && from != to) {
                val connectionType = ConnectionType.RELATED // Default, could be parsed from link
                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = from,
                    to = to,
                    type = connectionType
                )
            }
        }

        return connections
    }

    private fun readLtprojEndpointFromInkLink(uid: String, projectId: ProjectId): WorkspaceConnectionEndpoint? {
        // This would need to look up the endpoint by UID in the entities
        // For now, return a WorkspaceObject with the UID
        return WorkspaceConnectionEndpoint.WorkspaceObject(
            objectId = WorkspaceObjectId(uid)
        )
    }

    /**
     * Reads workspace connections (links) from the LiquidText sidecar JSON.
     *
     * Looks for a "connections", "links", or "relationships" array at the root.
     * Each entry is expected to have "from" and "to" objects with "type" and
     * endpoint-specific fields. Supported types:
     *   - "WORKSPACE_POINT": { "x": Float, "y": Float }
     *   - "WORKSPACE_OBJECT": { "objectId": String }
     *   - "DOCUMENT_SOURCE": { "documentId": String, "anchor": {...} }
     */
    private fun readWorkspaceConnections(
        root: JSONObject,
        projectId: ProjectId
    ): List<PersistedWorkspaceConnection> {
        val connectionsArray =
            root.optJSONArray("connections")
                ?: root.optJSONArray("links")
                ?: root.optJSONArray("relationships")
                ?: return emptyList()

        android.util.Log.i(
            "LtprojImporter",
            "Found ${connectionsArray.length()} connections in ltproj"
        )

        val connections = ArrayList<PersistedWorkspaceConnection>()

        for (index in 0 until connectionsArray.length()) {
            val connJson =
                connectionsArray.optJSONObject(index) ?: continue

            val typeName =
                connJson.optString("type", "RELATED")
            val connectionType =
                when (typeName) {
                    "RELATED" -> ConnectionType.RELATED
                    "SUPPORTS" -> ConnectionType.SUPPORTS
                    "CONTRADICTS" -> ConnectionType.CONTRADICTS
                    "DERIVED" -> ConnectionType.DERIVED
                    else -> ConnectionType.RELATED
                }

            val from =
                readLtprojEndpoint(
                    connJson.optJSONObject("from"),
                    projectId
                ) ?: continue
            val to =
                readLtprojEndpoint(
                    connJson.optJSONObject("to"),
                    projectId
                ) ?: continue

            if (from == to) continue

            android.util.Log.d(
                "LtprojImporter",
                "Imported connection $index: ${from} -> ${to} (type=$connectionType)"
            )

            connections +=
                PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = from,
                    to = to,
                    type = connectionType
                )
        }

        return connections
    }

    private fun readLtprojEndpoint(
        endpointJson: JSONObject?,
        projectId: ProjectId
    ): WorkspaceConnectionEndpoint? {
        if (endpointJson == null) return null

        val type = endpointJson.optString("type", "").uppercase()

        return when (type) {
            "WORKSPACE_POINT", "POINT", "WORKSPACEPOINT" -> {
                val x = endpointJson.optDouble("x", 0.0).toFloat()
                val y = endpointJson.optDouble("y", 0.0).toFloat()
                WorkspaceConnectionEndpoint.WorkspacePoint(x = x, y = y)
            }

            "WORKSPACE_OBJECT", "OBJECT", "WORKSPACEOBJECT" -> {
                val objectId =
                    endpointJson.optString("objectId", "")
                        .takeIf { it.isNotBlank() } ?: return null
                WorkspaceConnectionEndpoint.WorkspaceObject(
                    objectId = WorkspaceObjectId(objectId)
                )
            }

            "DOCUMENT_SOURCE", "SOURCE", "DOCUMENTSOURCE", "DOCUMENT_ANCHOR", "ANCHOR" -> {
                val documentId =
                    endpointJson.optString("documentId", "")
                        .takeIf { it.isNotBlank() } ?: return null
                val anchorJson =
                    endpointJson.optJSONObject("anchor")
                        ?: endpointJson.optJSONObject("sourceAnchor")
                        ?: return null
                val sourceAnchor =
                    decodeSourceAnchor(anchorJson, DocumentId(documentId))
                WorkspaceConnectionEndpoint.DocumentSource(
                    documentId = DocumentId(documentId),
                    sourceAnchor = sourceAnchor
                )
            }

            else -> null
        }
    }

    private fun decodeSourceAnchor(
        anchorJson: JSONObject,
        documentId: DocumentId
    ): SourceAnchor {
        // Best-effort decode of a LiquidText source anchor.
        // Falls back to a minimal anchor if fields are missing.
        val text = anchorJson.optString("text", "")
            .takeIf { it.isNotEmpty() } ?: "[anchor]"
        val startChar = anchorJson.optInt("startCharacter", 0)
        val endChar =
            anchorJson.optInt("endCharacter", startChar + text.length)

        // Try multiple possible field names for rectangle coordinates
        val rectLeft = anchorJson.optDouble("rectLeft", -1.0)
        val rectTop = anchorJson.optDouble("rectTop", -1.0)
        val rectRight = anchorJson.optDouble("rectRight", -1.0)
        val rectBottom = anchorJson.optDouble("rectBottom", -1.0)

        // Also try alternative field names
        val altPageIndex = anchorJson.optInt("page", -1)
        val pageIndex = if (altPageIndex >= 0) altPageIndex else anchorJson.optInt("pageIndex", 0)

        var finalLeft = rectLeft
        var finalTop = rectTop
        var finalRight = rectRight
        var finalBottom = rectBottom

        // If coordinates are missing, try alternative field names
        if (finalLeft < 0) finalLeft = anchorJson.optDouble("left", 0.0)
        if (finalTop < 0) finalTop = anchorJson.optDouble("top", 0.0)
        if (finalRight < 0) finalRight = anchorJson.optDouble("right", finalLeft + 100.0)
        if (finalBottom < 0) finalBottom = anchorJson.optDouble("bottom", finalTop + 20.0)

        // Also try x,y,width,height format
        if (finalLeft < 0) {
            val x = anchorJson.optDouble("x", 0.0)
            val y = anchorJson.optDouble("y", 0.0)
            val w = anchorJson.optDouble("width", 100.0)
            val h = anchorJson.optDouble("height", 20.0)
            finalLeft = x
            finalTop = y
            finalRight = x + w
            finalBottom = y + h
        }

        // Log the raw coordinates for debugging
        android.util.Log.d("LtprojImporter", "Anchor coords: page=$pageIndex, rect=[$finalLeft,$finalTop,$finalRight,$finalBottom], text='$text'")

        // Also log page dimensions if available
        val pageWidth = anchorJson.optDouble("pageWidth", -1.0)
        val pageHeight = anchorJson.optDouble("pageHeight", -1.0)
        if (pageWidth > 0 && pageHeight > 0) {
            android.util.Log.d("LtprojImporter", "  Page dimensions: ${pageWidth}x$pageHeight")
        }

        return SourceAnchor(
            documentId = documentId,
            pageIndex = pageIndex.coerceAtLeast(0),
            range =
                TextRange(
                    startCharacter = startChar,
                    endCharacter = endChar.coerceAtLeast(startChar)
                ),
            selectedText = text,
            rectangles =
                listOf(
                    TextRect(
                        left = finalLeft,
                        top = finalTop,
                        right = finalRight,
                        bottom = finalBottom
                    )
                )
        )
    }

    /** Returns (width, height). The source PageConfiguration stores (height, width). */
    private fun readWorkspacePageDimensions(
        root: JSONObject,
        expectedPageId: String
    ): Pair<Double, Double> {
        val sourceEntities = root.optJSONObject("sourceEntities")
            ?: throw IOException("LiquidText sidecar does not preserve sourceEntities.")
        val pages = sourceEntities.optJSONArray("WorkspacePages")
            ?: throw IOException("LiquidText sidecar has no WorkspacePages metadata.")
        for (index in 0 until pages.length()) {
            val page = pages.optJSONObject(index) ?: continue
            if (page.optString("Id") != expectedPageId) continue
            val encoded = page.optString("PageConfiguration", "")
            if (encoded.isBlank()) continue
            val bytes = try {
                Base64.decode(encoded, Base64.DEFAULT)
            } catch (error: IllegalArgumentException) {
                throw IOException("Workspace PageConfiguration is not valid Base64.", error)
            }
            val outer = readWireFields(bytes)
            val sizeMessage = outer.firstOrNull { it.number == 2 && it.wireType == 2 }?.bytes
                ?: continue
            val sizeFields = readWireFields(sizeMessage)
            val first = sizeFields.firstOrNull { it.number == 1 && it.wireType == 1 }
                ?.bytes?.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).double }
            val second = sizeFields.firstOrNull { it.number == 2 && it.wireType == 1 }
                ?.bytes?.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).double }
            if (first != null && second != null && first.isFinite() && second.isFinite() && first > 0.0 && second > 0.0) {
                // Verified page configuration order: height=1400, width=850.
                return second to first
            }
        }
        throw IOException("Could not decode verified LiquidText workspace page dimensions.")
    }

    private fun sourceAbgrToAndroidArgb(source: Int): Int {
        val alpha = (source ushr 24) and 0xFF
        val red = source and 0xFF
        val green = (source ushr 8) and 0xFF
        val blue = (source ushr 16) and 0xFF
        return (alpha shl 24) or (red shl 16) or (green shl 8) or blue
    }

    private data class WireField(
        val number: Int,
        val wireType: Int,
        val bytes: ByteArray? = null
    )

    private fun readWireFields(source: ByteArray): List<WireField> {
        var offset = 0
        val result = ArrayList<WireField>()
        while (offset < source.size) {
            val (tag, afterTag) = readVarint(source, offset)
            offset = afterTag
            val number = (tag ushr 3).toInt()
            val wireType = (tag and 7L).toInt()
            if (number <= 0) throw IOException("Invalid protobuf field number in workspace metadata.")
            when (wireType) {
                0 -> offset = readVarint(source, offset).second
                1 -> {
                    if (offset > source.size - 8) throw IOException("Truncated workspace metadata.")
                    result += WireField(number, wireType, source.copyOfRange(offset, offset + 8))
                    offset += 8
                }
                2 -> {
                    val (length, next) = readVarint(source, offset)
                    offset = next
                    if (length < 0 || length > Int.MAX_VALUE || offset > source.size - length.toInt()) {
                        throw IOException("Invalid workspace metadata field length.")
                    }
                    val end = offset + length.toInt()
                    result += WireField(number, wireType, source.copyOfRange(offset, end))
                    offset = end
                }
                5 -> {
                    if (offset > source.size - 4) throw IOException("Truncated workspace metadata.")
                    result += WireField(number, wireType, source.copyOfRange(offset, offset + 4))
                    offset += 4
                }
                else -> throw IOException("Unsupported workspace metadata wire type $wireType.")
            }
        }
        return result
    }

    private fun readVarint(source: ByteArray, start: Int): Pair<Long, Int> {
        var offset = start
        var result = 0L
        var shift = 0
        while (shift < 64) {
            if (offset >= source.size) throw IOException("Truncated workspace metadata varint.")
            val byte = source[offset++].toInt() and 0xFF
            if (shift == 63 && (byte and 0x7E) != 0) throw IOException("Workspace metadata varint overflow.")
            result = result or ((byte and 0x7F).toLong() shl shift)
            if ((byte and 0x80) == 0) return result to offset
            shift += 7
        }
        throw IOException("Invalid workspace metadata varint.")
    }

    // =====================================================================
    // COMPREHENSIVE ENTITY PARSING
    // =====================================================================

    /**
     * Builds a map of all entities by their UID for cross-referencing
     */
    private fun buildEntityMap(root: JSONObject): Map<String, JSONObject> {
        val entities = mutableMapOf<String, JSONObject>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return entities

        // Collect all entity arrays
        val arrays = listOf(
            entitiesJson.optJSONArray("InkSurfaces"),
            entitiesJson.optJSONArray("InkLinks"),
            entitiesJson.optJSONArray("LinkEndpoints"),
            entitiesJson.optJSONArray("InkSurfaces"),
            entitiesJson.optJSONArray("InkSubArchives"),
            entitiesJson.optJSONArray("WorkspacePages"),
            entitiesJson.optJSONArray("Documents"),
            entitiesJson.optJSONArray("LinkEndpoints"),
            entitiesJson.optJSONArray("Workspaces"),
            entitiesJson.optJSONArray("Desktops"),
            entitiesJson.optJSONArray("MultiDocs"),
            entitiesJson.optJSONArray("InkSubArchives"),
            entitiesJson.optJSONArray("InkLinks"),
            entitiesJson.optJSONArray("InkSurfaces"),
            entitiesJson.optJSONArray("WorkspacePages"),
            entitiesJson.optJSONArray("Documents"),
            entitiesJson.optJSONArray("LinkEndpoints"),
            entitiesJson.optJSONArray("Workspaces"),
            entitiesJson.optJSONArray("Desktops"),
            entitiesJson.optJSONArray("MultiDocs"),
            entitiesJson.optJSONArray("InkSubArchives")
        )

        for (array in arrays.filterNotNull()) {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i)
                if (obj != null) {
                    // Try multiple ID fields
                    val id = obj.optString("Id")
                        ?: obj.optString("ObjUID")
                        ?: obj.optString("Id")
                        ?: obj.optString("UID")
                        ?: obj.optString("id")
                        ?: obj.optString("uid")
                        ?: ""
                    if (id.isNotBlank()) {
                        entities[id] = obj
                    }
                }
        }
        return entities
    }

    /**
     * Parses LinkEndpoints from Entities.json and creates connections
     * LinkEndpoints define connection endpoints with stable coordinates
     */
    private fun parseLinkEndpoints(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val linkEndpoints = entitiesJson.optJSONArray("LinkEndpoints")
        if (linkEndpoints == null) return emptyList()

        android.util.Log.i(
            "LtprojImporter",
            "Found ${linkEndpoints.length()} LinkEndpoints in ltproj"
        )

        val endpointMap = mutableMapOf<String, WorkspaceConnectionEndpoint>()

        // First pass: parse all endpoints
        for (i in 0 until linkEndpoints.length()) {
            val endpoint = linkEndpoints.optJSONObject(i) ?: continue
            val id = endpoint.optString("Id") ?: endpoint.optString("ObjUID") ?: endpoint.optString("Id") ?: continue
            val attachedTo = endpoint.optString("AttachedTo") ?: continue
            val pointsToUIDs = endpoint.optString("PointsToUIDs") ?: ""
            val linkEndpointType = endpoint.optInt("LinkEndpointType", 5)
            val attachedToType = endpoint.optInt("AttachedToType", 5)

            // Parse stable coordinates (base64 encoded)
            val stableULCorner = decodeBase64Point(endpoint.optString("StableULCorner"))
            val stableBRCorner = decodeBase64Point(endpoint.optString("StableBRCorner"))
            val pointingAngle = endpoint.optDouble("PointingAngle_whenUsedWithInk", 0.0)

            val endpointObj = when {
                attachedToType == 1 || attachedToType == 4 -> { // Document or Workspace Object
                    // Document source
                    val docId = attachedTo.takeIf { it.isNotBlank() } ?: continue
                    val anchorJson = JSONObject().apply {
                        put("pageIndex", 0)
                        put("text", "")
                        put("rectLeft", stableULCorner.x.toDouble())
                        put("rectTop", stableULCorner.y.toDouble())
                        put("rectRight", stableBRCorner.x.toDouble())
                        put("rectBottom", stableBRCorner.y.toDouble())
                    }
                    val sourceAnchor = decodeSourceAnchor(JSONObject().apply {
                        put("pageIndex", 0)
                        put("text", "")
                        put("rectLeft", stableULCorner.x.toDouble())
                        put("rectTop", stableULCorner.y.toDouble())
                        put("rectRight", stableBRCorner.x.toDouble())
                        put("rectBottom", stableBRCorner.y.toDouble())
                        put("startCharacter", 0)
                        put("endCharacter", 0)
                    }, DocumentId(attachedTo))
                    WorkspaceConnectionEndpoint.DocumentSource(
                        documentId = DocumentId(attachedTo),
                        sourceAnchor = SourceAnchor(
                            documentId = DocumentId(attachedTo),
                            pageIndex = 0,
                            range = TextRange(startCharacter = 0, endCharacter = 0),
                            selectedText = "",
                            rectangles = listOf(TextRect(
                                left = stableULCorner.x.toDouble(),
                                top = stableULCorner.y.toDouble(),
                                right = stableBRCorner.x.toDouble(),
                                bottom = stableBRCorner.y.toDouble()
                            ))
                        )
                    )
                }
                else -> {
                    // Workspace point
                    WorkspaceConnectionEndpoint.WorkspacePoint(
                        x = stableULCorner.x,
                        y = stableULCorner.y
                    )
                }
            }

            endpointMap[id] = endpointObj
        }

        // Second pass: create connections from PointsToUIDs
        for (i in 0 until linkEndpoints.length()) {
            val endpoint = linkEndpoints.optJSONObject(i) ?: continue
            val id = endpoint.optString("Id") ?: endpoint.optString("ObjUID") ?: endpoint.optString("Id") ?: continue
            val pointsToUIDs = endpoint.optString("PointsToUIDs") ?: ""
            if (pointsToUIDs.isBlank()) continue

            val fromEndpoint = endpointMap[id] ?: continue
            val toUids = pointsToUIDs.split(",").map { it.trim() }.filter { it.isNotBlank() }

            for (toUid in toUids) {
                val toEndpoint = endpointMap[toUid] ?: continue
                val connectionType = ConnectionType.RELATED

                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = fromEndpoint,
                    to = toEndpoint,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    /**
     * Decodes a base64 encoded point from LiquidText
     * Format appears to be base64 encoded protobuf or custom binary format
     */
    private fun decodeBase64Point(base64: String): PointF {
        if (base64.isBlank()) return PointF(0f, 0f)
        try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            if (bytes.size >= 8) {
                val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val x = buffer.float
                val y = buffer.float
                return PointF(x, y)
            }
        } catch (e: Exception) {
            android.util.Log.w("LtprojImporter", "Failed to decode base64 point: $base64", e)
        }
        return PointF(0f, 0f)
    }

    /**
     * Parses InkLinks from Entities.json and creates connections with strokes
     */
    private fun parseInkLinks(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        android.util.Log.i(
            "LtprojImporter",
            "Found ${inkLinks.length()} InkLinks in ltproj"
        )

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val id = link.optString("Id") ?: link.optString("ObjUID") ?: link.optString("Id") ?: continue
            val end1 = link.optString("End1") ?: continue
            val end2 = link.optString("End2") ?: continue
            val inSurface = link.optString("InSurface") ?: ""

            val from = readLtprojEndpointFromInkLink(end1)
            val to = readLtprojEndpointFromInkLink(end2)

            if (from != null && to != null && from != to) {
                val connectionType = ConnectionType.RELATED
                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = from,
                    to = to,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    /**
     * Parses InkLink strokes from InkStrokeList (base64 encoded)
     */
    private fun parseInkLinkStrokes(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceStroke> {
        val strokes = ArrayList<PersistedWorkspaceStroke>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val inkStrokeList = link.optString("InkStrokeList") ?: ""
            if (inkStrokeList.isBlank()) continue

            try {
                val decoded = Base64.decode(inkStrokeList, Base64.DEFAULT)
                val json = String(decoded, Charsets.UTF_8)
                val strokesJson = JSONObject(json)

                val strokesArray = strokesJson.optJSONArray("strokes") ?: continue

                for (i in 0 until strokesArray.length()) {
                    val strokeJson = strokesArray.optJSONObject(i) ?: continue
                    val pointsJson = strokeJson.optJSONArray("points") ?: continue

                    val points = ArrayList<StrokePoint>(pointsJson.length())
                    for (pointIndex in 0 until pointsJson.length()) {
                        val point = pointsJson.optJSONObject(pointIndex) ?: continue
                        val x = point.optDouble("x", Double.NaN)
                        val y = point.optDouble("y", Double.NaN)
                        if (!x.isFinite() || !y.isFinite()) continue
                        val points = ArrayList<StrokePoint>(1)
                        points += StrokePoint(
                            x = x.toFloat(),
                            y = y.toFloat(),
                            pressure = DEFAULT_PRESSURE,
                            timestampNanos = 0L
                        )
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("LtprojImporter", "Failed to parse InkLink strokes", e)
            }
        }

        return emptyList()
    }

    /**
     * Parses InkLink connections from Entities.json
     */
    private fun parseInkLinkConnections(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val end1 = link.optString("End1") ?: continue
            val end2 = link.optString("End2") ?: continue

            val from = readLtprojEndpointFromInkLink(link.optString("End1"))
            val to = readLtprojEndpointFromInkLink(link.optString("End2"))

            if (from != null && to != null && from != to) {
                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = from,
                    to = to,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    private fun readLtprojEndpointFromInkLink(uid: String): WorkspaceConnectionEndpoint? {
        return WorkspaceConnectionEndpoint.WorkspaceObject(
            objectId = WorkspaceObjectId(uid)
        )
    }

    /**
     * Parses LinkEndpoints from Entities.json and creates connections
     * LinkEndpoints define connection endpoints with stable coordinates
     */
    private fun parseLinkEndpoints(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val linkEndpoints = entitiesJson.optJSONArray("LinkEndpoints")
        if (linkEndpoints == null) return emptyList()

        android.util.Log.i(
            "LtprojImporter",
            "Found ${linkEndpoints.length()} LinkEndpoints in ltproj"
        )

        val endpointMap = mutableMapOf<String, WorkspaceConnectionEndpoint>()

        // First pass: parse all endpoints
        for (i in 0 until linkEndpoints.length()) {
            val endpoint = linkEndpoints.optJSONObject(i) ?: continue
            val id = endpoint.optString("Id") ?: endpoint.optString("ObjUID") ?: endpoint.optString("Id") ?: continue
            val attachedTo = endpoint.optString("AttachedTo") ?: continue
            val pointsToUIDs = endpoint.optString("PointsToUIDs") ?: ""
            val linkEndpointType = endpoint.optInt("LinkEndpointType", 5)
            val attachedToType = endpoint.optInt("AttachedToType", 5)

            // Parse stable coordinates (base64 encoded)
            val stableULCorner = decodeBase64Point(endpoint.optString("StableULCorner"))
            val stableBRCorner = decodeBase64Point(endpoint.optString("StableBRCorner"))
            val pointingAngle = endpoint.optDouble("PointingAngle_whenUsedWithInk", 0.0)

            val endpointObj = when {
                endpoint.optInt("LinkEndpointType", 5) == 5 -> {
                    // Document source anchor
                    val docId = attachedTo.takeIf { it.isNotBlank() } ?: continue
                    val anchorJson = JSONObject().apply {
                        put("pageIndex", 0)
                        put("text", "")
                        put("rectLeft", endpointMap[id]?.let { it.x } ?: 0.0)
                        put("rectTop", endpointMap[id]?.let { it.y } ?: 0.0)
                        put("rectRight", endpointMap[id]?.let { it.x } ?: 100.0)
                        put("rectBottom", endpointMap[id]?.let { it.y } ?: 100.0)
                    }
                    WorkspaceConnectionEndpoint.DocumentSource(
                        documentId = DocumentId(attachedTo),
                        sourceAnchor = SourceAnchor(
                            documentId = DocumentId(attachedTo),
                            pageIndex = 0,
                            range = TextRange(startCharacter = 0, endCharacter = 0),
                            selectedText = "",
                            rectangles = listOf(TextRect(
                                left = 0.0,
                                top = 0.0,
                                right = 100.0,
                                bottom = 100.0
                            ))
                        )
                    )
                }
                else -> {
                    // Workspace point
                    WorkspaceConnectionEndpoint.WorkspacePoint(
                        x = 0f,
                        y = 0f
                    )
                }
            }

            endpointMap[id] = endpointObj
        }

        // Second pass: create connections from PointsToUIDs
        for (i in 0 until linkEndpoints.length()) {
            val endpoint = linkEndpoints.optJSONObject(i) ?: continue
            val id = endpoint.optString("Id") ?: endpoint.optString("ObjUID") ?: endpoint.optString("Id") ?: continue
            val pointsToUIDs = endpoint.optString("PointsToUIDs") ?: ""
            if (pointsToUIDs.isBlank()) continue

            val fromEndpoint = endpointMap[id] ?: continue
            val toUids = pointsToUIDs.split(",").map { it.trim() }.filter { it.isNotBlank() }

            for (toUid in toUids) {
                val toEndpoint = endpointMap[toUid] ?: continue
                val connectionType = ConnectionType.RELATED

                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = fromEndpoint,
                    to = toEndpoint,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    /**
     * Decodes a base64 encoded point from LiquidText
     * Format appears to be base64 encoded protobuf or custom binary format
     */
    private fun decodeBase64Point(base64: String): PointF {
        if (base64.isBlank()) return PointF(0f, 0f)
        try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            if (bytes.size >= 8) {
                val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val x = buffer.float
                val y = buffer.float
                return PointF(x, y)
            }
        } catch (e: Exception) {
            android.util.Log.w("LtprojImporter", "Failed to decode base64 point: $base64", e)
        }
        return PointF(0f, 0f)
    }

    /**
     * Parses InkLinks from Entities.json and creates connections
     */
    private fun parseInkLinks(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        android.util.Log.i(
            "LtprojImporter",
            "Found ${inkLinks.length()} InkLinks in ltproj"
        )

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val id = link.optString("Id") ?: link.optString("ObjUID") ?: link.optString("Id") ?: continue
            val end1 = link.optString("End1") ?: continue
            val end2 = link.optString("End2") ?: continue
            val inSurface = link.optString("InSurface") ?: ""

            val from = readLtprojEndpointFromInkLink(end1)
            val to = readLtprojEndpointFromInkLink(end2)

            if (from != null && to != null && from != to) {
                val connectionType = ConnectionType.RELATED
                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = from,
                    to = to,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    /**
     * Parses InkLink strokes from InkStrokeList (base64 encoded)
     */
    private fun parseInkLinkStrokes(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceStroke> {
        val strokes = ArrayList<PersistedWorkspaceStroke>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val inkStrokeList = link.optString("InkStrokeList") ?: ""
            if (inkStrokeList.isBlank()) continue

            try {
                val decoded = Base64.decode(inkStrokeList, Base64.DEFAULT)
                val json = String(decoded, Charsets.UTF_8)
                val strokesJson = JSONObject(json)

                val strokesArray = strokesJson.optJSONArray("strokes") ?: continue

                for (i in 0 until strokesArray.length()) {
                    val strokeJson = strokesArray.optJSONObject(i) ?: continue
                    val pointsJson = strokeJson.optJSONArray("points") ?: continue

                    val points = ArrayList<StrokePoint>(pointsJson.length())
                    for (pointIndex in 0 until pointsJson.length()) {
                        val point = pointsJson.optJSONObject(pointIndex) ?: continue
                        val x = point.optDouble("x", Double.NaN)
                        val y = point.optDouble("y", Double.NaN)
                        if (!x.isFinite() || !y.isFinite()) continue
                        points += StrokePoint(
                            x = x.toFloat(),
                            y = y.toFloat(),
                            pressure = DEFAULT_PRESSURE,
                            timestampNanos = 0L
                        )
                    }

                    if (points.isNotEmpty()) {
                        strokes += PersistedWorkspaceStroke(
                            id = StrokeId.new(),
                            points = points,
                            tool = InkTool.PEN,
                            width = NATIVE_PEN_WIDTH,
                            opacity = NATIVE_PEN_OPACITY,
                            colorArgb = 0xFF0000FF.toInt(), // Default red color
                            coordinateSpace = AnnotationSpace.WORKSPACE
                        )
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("LtprojImporter", "Failed to parse InkLink strokes", e)
            }
        }

        return strokes
    }

    /**
     * Parses InkLink connections from Entities.json
     */
    private fun parseInkLinkConnections(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val end1 = link.optString("End1") ?: continue
            val end2 = link.optString("End2") ?: continue

            val from = readLtprojEndpointFromInkLink(link.optString("End1"))
            val to = readLtprojEndpointFromInkLink(link.optString("End2"))

            if (from != null && to != null && from != to) {
                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = from,
                    to = to,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    private fun readLtprojEndpointFromInkLink(uid: String): WorkspaceConnectionEndpoint? {
        return WorkspaceConnectionEndpoint.WorkspaceObject(
            objectId = WorkspaceObjectId(uid)
        )
    }

    /**
     * Parses LinkEndpoints from Entities.json and creates connections
     * LinkEndpoints define connection endpoints with stable coordinates
     */
    private fun parseLinkEndpoints(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val linkEndpoints = entitiesJson.optJSONArray("LinkEndpoints")
        if (linkEndpoints == null) return emptyList()

        android.util.Log.i(
            "LtprojImporter",
            "Found ${linkEndpoints.length()} LinkEndpoints in ltproj"
        )

        val endpointMap = mutableMapOf<String, WorkspaceConnectionEndpoint>()

        // First pass: parse all endpoints
        for (i in 0 until linkEndpoints.length()) {
            val endpoint = linkEndpoints.optJSONObject(i) ?: continue
            val id = endpoint.optString("Id") ?: endpoint.optString("ObjUID") ?: endpoint.optString("Id") ?: continue
            val attachedTo = endpoint.optString("AttachedTo") ?: continue
            val pointsToUIDs = endpoint.optString("PointsToUIDs") ?: ""
            val linkEndpointType = endpoint.optInt("LinkEndpointType", 5)
            val attachedToType = endpoint.optInt("AttachedToType", 5)

            // Parse stable coordinates (base64 encoded)
            val stableULCorner = decodeBase64Point(endpoint.optString("StableULCorner"))
            val stableBRCorner = decodeBase64Point(endpoint.optString("StableBRCorner"))
            val pointingAngle = endpoint.optDouble("PointingAngle_whenUsedWithInk", 0.0)

            val endpointObj = when {
                attachedToType == 1 || attachedToType == 4 -> { // Document or Workspace Object
                    // Document source
                    val docId = attachedTo.takeIf { it.isNotBlank() } ?: continue
                    val anchorJson = JSONObject().apply {
                        put("pageIndex", 0)
                        put("text", "")
                        put("rectLeft", stableULCorner.x.toDouble())
                        put("rectTop", stableULCorner.y.toDouble())
                        put("rectRight", stableBRCorner.x.toDouble())
                        put("rectBottom", stableBRCorner.y.toDouble())
                    }
                    val sourceAnchor = decodeSourceAnchor(JSONObject().apply {
                        put("pageIndex", 0)
                        put("text", "")
                        put("rectLeft", stableULCorner.x.toDouble())
                        put("rectTop", stableULCorner.y.toDouble())
                        put("rectRight", stableBRCorner.x.toDouble())
                        put("rectBottom", stableBRCorner.y.toDouble())
                        put("startCharacter", 0)
                        put("endCharacter", 0)
                    }, DocumentId(attachedTo))
                    WorkspaceConnectionEndpoint.DocumentSource(
                        documentId = DocumentId(attachedTo),
                        sourceAnchor = SourceAnchor(
                            documentId = DocumentId(attachedTo),
                            pageIndex = 0,
                            range = TextRange(startCharacter = 0, endCharacter = 0),
                            selectedText = "",
                            rectangles = listOf(TextRect(
                                left = stableULCorner.x.toDouble(),
                                top = stableULCorner.y.toDouble(),
                                right = stableBRCorner.x.toDouble(),
                                bottom = stableBRCorner.y.toDouble()
                            ))
                        )
                    )
                }
                else -> {
                    // Workspace point
                    WorkspaceConnectionEndpoint.WorkspacePoint(
                        x = stableULCorner.x,
                        y = stableULCorner.y
                    )
                }
            }

            endpointMap[id] = endpointObj
        }

        // Second pass: create connections from PointsToUIDs
        for (i in 0 until linkEndpoints.length()) {
            val endpoint = linkEndpoints.optJSONObject(i) ?: continue
            val id = endpoint.optString("Id") ?: endpoint.optString("ObjUID") ?: endpoint.optString("Id") ?: continue
            val pointsToUIDs = endpoint.optString("PointsToUIDs") ?: ""
            if (pointsToUIDs.isBlank()) continue

            val fromEndpoint = endpointMap[id] ?: continue
            val toUids = pointsToUIDs.split(",").map { it.trim() }.filter { it.isNotBlank() }

            for (toUid in toUids) {
                val toEndpoint = endpointMap[toUid] ?: continue
                val connectionType = ConnectionType.RELATED

                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = fromEndpoint,
                    to = toEndpoint,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    /**
     * Decodes a base64 encoded point from LiquidText
     * Format appears to be base64 encoded protobuf or custom binary format
     */
    private fun decodeBase64Point(base64: String): PointF {
        if (base64.isBlank()) return PointF(0f, 0f)
        try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            if (bytes.size >= 8) {
                val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val x = buffer.float
                val y = buffer.float
                return PointF(x, y)
            }
        } catch (e: Exception) {
            android.util.Log.w("LtprojImporter", "Failed to decode base64 point: $base64", e)
        }
        return PointF(0f, 0f)
    }

    /**
     * Parses InkLinks from Entities.json and creates connections
     */
    private fun parseInkLinks(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        android.util.Log.i(
            "LtprojImporter",
            "Found ${inkLinks.length()} InkLinks in ltproj"
        )

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val id = link.optString("Id") ?: link.optString("ObjUID") ?: link.optString("Id") ?: continue
            val end1 = link.optString("End1") ?: continue
            val end2 = link.optString("End2") ?: continue
            val inSurface = link.optString("InSurface") ?: ""

            val from = readLtprojEndpointFromInkLink(end1)
            val to = readLtprojEndpointFromInkLink(end2)

            if (from != null && to != null && from != to) {
                val connectionType = ConnectionType.RELATED
                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = from,
                    to = to,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    /**
     * Parses InkLink strokes from InkStrokeList (base64 encoded)
     */
    private fun parseInkLinkStrokes(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceStroke> {
        val strokes = ArrayList<PersistedWorkspaceStroke>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val inkStrokeList = link.optString("InkStrokeList") ?: ""
            if (inkStrokeList.isBlank()) continue

            try {
                val decoded = Base64.decode(inkStrokeList, Base64.DEFAULT)
                val json = String(decoded, Charsets.UTF_8)
                val strokesJson = JSONObject(json)

                val strokesArray = strokesJson.optJSONArray("strokes") ?: continue

                for (i in 0 until strokesArray.length()) {
                    val strokeJson = strokesArray.optJSONObject(i) ?: continue
                    val pointsJson = strokeJson.optJSONArray("points") ?: continue

                    val points = ArrayList<StrokePoint>(pointsJson.length())
                    for (pointIndex in 0 until pointsJson.length()) {
                        val point = pointsJson.optJSONObject(pointIndex) ?: continue
                        val x = point.optDouble("x", Double.NaN)
                        val y = point.optDouble("y", Double.NaN)
                        if (!x.isFinite() || !y.isFinite()) continue
                        points += StrokePoint(
                            x = x.toFloat(),
                            y = y.toFloat(),
                            pressure = DEFAULT_PRESSURE,
                            timestampNanos = 0L
                        )
                    }

                    if (points.isNotEmpty()) {
                        strokes += PersistedWorkspaceStroke(
                            id = StrokeId.new(),
                            points = points,
                            tool = InkTool.PEN,
                            width = NATIVE_PEN_WIDTH,
                            opacity = NATIVE_PEN_OPACITY,
                            colorArgb = 0xFF0000FF.toInt(), // Default red color
                            coordinateSpace = AnnotationSpace.WORKSPACE
                        )
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("LtprojImporter", "Failed to parse InkLink strokes", e)
            }
        }

        return strokes
    }

    /**
     * Parses InkLink connections from Entities.json
     */
    private fun parseInkLinkConnections(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val end1 = link.optString("End1") ?: continue
            val end2 = link.optString("End2") ?: continue

            val from = readLtprojEndpointFromInkLink(link.optString("End1"))
            val to = readLtprojEndpointFromInkLink(link.optString("End2"))

            if (from != null && to != null && from != to) {
                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = from,
                    to = to,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    private fun readLtprojEndpointFromInkLink(uid: String): WorkspaceConnectionEndpoint? {
        return WorkspaceConnectionEndpoint.WorkspaceObject(
            objectId = WorkspaceObjectId(uid)
        )
    }

    /**
     * Parses LinkEndpoints from Entities.json and creates connections
     * LinkEndpoints define connection endpoints with stable coordinates
     */
    private fun parseLinkEndpoints(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val linkEndpoints = entitiesJson.optJSONArray("LinkEndpoints")
        if (linkEndpoints == null) return emptyList()

        android.util.Log.i(
            "LtprojImporter",
            "Found ${linkEndpoints.length()} LinkEndpoints in ltproj"
        )

        val endpointMap = mutableMapOf<String, WorkspaceConnectionEndpoint>()

        // First pass: parse all endpoints
        for (i in 0 until linkEndpoints.length()) {
            val endpoint = linkEndpoints.optJSONObject(i) ?: continue
            val id = endpoint.optString("Id") ?: endpoint.optString("ObjUID") ?: endpoint.optString("Id") ?: continue
            val attachedTo = endpoint.optString("AttachedTo") ?: continue
            val pointsToUIDs = endpoint.optString("PointsToUIDs") ?: ""
            val linkEndpointType = endpoint.optInt("LinkEndpointType", 5)
            val attachedToType = endpoint.optInt("AttachedToType", 5)

            // Parse stable coordinates (base64 encoded)
            val stableULCorner = decodeBase64Point(endpoint.optString("StableULCorner"))
            val stableBRCorner = decodeBase64Point(endpoint.optString("StableBRCorner"))
            val pointingAngle = endpoint.optDouble("PointingAngle_whenUsedWithInk", 0.0)

            val endpointObj = when {
                attachedToType == 1 || attachedToType == 4 -> { // Document or Workspace Object
                    // Document source
                    val docId = attachedTo.takeIf { it.isNotBlank() } ?: continue
                    val anchorJson = JSONObject().apply {
                        put("pageIndex", 0)
                        put("text", "")
                        put("rectLeft", stableULCorner.x.toDouble())
                        put("rectTop", stableULCorner.y.toDouble())
                        put("rectRight", stableBRCorner.x.toDouble())
                        put("rectBottom", stableBRCorner.y.toDouble())
                    }
                    val sourceAnchor = decodeSourceAnchor(JSONObject().apply {
                        put("pageIndex", 0)
                        put("text", "")
                        put("rectLeft", stableULCorner.x.toDouble())
                        put("rectTop", stableULCorner.y.toDouble())
                        put("rectRight", stableBRCorner.x.toDouble())
                        put("rectBottom", stableBRCorner.y.toDouble())
                        put("startCharacter", 0)
                        put("endCharacter", 0)
                    }, DocumentId(attachedTo))
                    WorkspaceConnectionEndpoint.DocumentSource(
                        documentId = DocumentId(attachedTo),
                        sourceAnchor = SourceAnchor(
                            documentId = DocumentId(attachedTo),
                            pageIndex = 0,
                            range = TextRange(startCharacter = 0, endCharacter = 0),
                            selectedText = "",
                            rectangles = listOf(TextRect(
                                left = stableULCorner.x.toDouble(),
                                top = stableULCorner.y.toDouble(),
                                right = stableBRCorner.x.toDouble(),
                                bottom = stableBRCorner.y.toDouble()
                            ))
                        )
                    )
                }
                else -> {
                    // Workspace point
                    WorkspaceConnectionEndpoint.WorkspacePoint(
                        x = stableULCorner.x,
                        y = stableULCorner.y
                    )
                }
            }

            endpointMap[id] = endpointObj
        }

        // Second pass: create connections from PointsToUIDs
        for (i in 0 until linkEndpoints.length()) {
            val endpoint = linkEndpoints.optJSONObject(i) ?: continue
            val id = endpoint.optString("Id") ?: endpoint.optString("ObjUID") ?: endpoint.optString("Id") ?: continue
            val pointsToUIDs = endpoint.optString("PointsToUIDs") ?: ""
            if (pointsToUIDs.isBlank()) continue

            val fromEndpoint = endpointMap[id] ?: continue
            val toUids = pointsToUIDs.split(",").map { it.trim() }.filter { it.isNotBlank() }

            for (toUid in toUids) {
                val toEndpoint = endpointMap[toUid] ?: continue
                val connectionType = ConnectionType.RELATED

                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = fromEndpoint,
                    to = toEndpoint,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    /**
     * Decodes a base64 encoded point from LiquidText
     * Format appears to be base64 encoded protobuf or custom binary format
     */
    private fun decodeBase64Point(base64: String): PointF {
        if (base64.isBlank()) return PointF(0f, 0f)
        try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            if (bytes.size >= 8) {
                val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val x = buffer.float
                val y = buffer.float
                return PointF(x, y)
            }
        } catch (e: Exception) {
            android.util.Log.w("LtprojImporter", "Failed to decode base64 point: $base64", e)
        }
        return PointF(0f, 0f)
    }

    /**
     * Parses InkLinks from Entities.json and creates connections
     */
    private fun parseInkLinks(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        android.util.Log.i(
            "LtprojImporter",
            "Found ${inkLinks.length()} InkLinks in ltproj"
        )

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val id = link.optString("Id") ?: link.optString("ObjUID") ?: link.optString("Id") ?: continue
            val end1 = link.optString("End1") ?: continue
            val end2 = link.optString("End2") ?: continue
            val inSurface = link.optString("InSurface") ?: ""

            val from = readLtprojEndpointFromInkLink(end1)
            val to = readLtprojEndpointFromInkLink(end2)

            if (from != null && to != null && from != to) {
                val connectionType = ConnectionType.RELATED
                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = from,
                    to = to,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    /**
     * Parses InkLink strokes from InkStrokeList (base64 encoded)
     */
    private fun parseInkLinkStrokes(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceStroke> {
        val strokes = ArrayList<PersistedWorkspaceStroke>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val inkStrokeList = link.optString("InkStrokeList") ?: ""
            if (inkStrokeList.isBlank()) continue

            try {
                val decoded = Base64.decode(inkStrokeList, Base64.DEFAULT)
                val json = String(decoded, Charsets.UTF_8)
                val strokesJson = JSONObject(json)

                val strokesArray = strokesJson.optJSONArray("strokes") ?: continue

                for (i in 0 until strokesArray.length()) {
                    val strokeJson = strokesArray.optJSONObject(i) ?: continue
                    val pointsJson = strokeJson.optJSONArray("points") ?: continue

                    val points = ArrayList<StrokePoint>(pointsJson.length())
                    for (pointIndex in 0 until pointsJson.length()) {
                        val point = pointsJson.optJSONObject(pointIndex) ?: continue
                        val x = point.optDouble("x", Double.NaN)
                        val y = point.optDouble("y", Double.NaN)
                        if (!x.isFinite() || !y.isFinite()) continue
                        points += StrokePoint(
                            x = x.toFloat(),
                            y = y.toFloat(),
                            pressure = DEFAULT_PRESSURE,
                            timestampNanos = 0L
                        )
                    }

                    if (points.isNotEmpty()) {
                        strokes += PersistedWorkspaceStroke(
                            id = StrokeId.new(),
                            points = points,
                            tool = InkTool.PEN,
                            width = NATIVE_PEN_WIDTH,
                            opacity = NATIVE_PEN_OPACITY,
                            colorArgb = 0xFF0000FF.toInt(), // Default red color
                            coordinateSpace = AnnotationSpace.WORKSPACE
                        )
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("LtprojImporter", "Failed to parse InkLink strokes", e)
            }
        }

        return strokes
    }

    /**
     * Parses InkLink connections from Entities.json
     */
    private fun parseInkLinkConnections(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val end1 = link.optString("End1") ?: continue
            val end2 = link.optString("End2") ?: continue

            val from = readLtprojEndpointFromInkLink(link.optString("End1"))
            val to = readLtprojEndpointFromInkLink(link.optString("End2"))

            if (from != null && to != null && from != to) {
                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = from,
                    to = to,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    private fun readLtprojEndpointFromInkLink(uid: String): WorkspaceConnectionEndpoint? {
        return WorkspaceConnectionEndpoint.WorkspaceObject(
            objectId = WorkspaceObjectId(uid)
        )
    }

    /**
     * Parses LinkEndpoints from Entities.json and creates connections
     * LinkEndpoints define connection endpoints with stable coordinates
     */
    private fun parseLinkEndpoints(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val linkEndpoints = entitiesJson.optJSONArray("LinkEndpoints")
        if (linkEndpoints == null) return emptyList()

        android.util.Log.i(
            "LtprojImporter",
            "Found ${linkEndpoints.length()} LinkEndpoints in ltproj"
        )

        val endpointMap = mutableMapOf<String, WorkspaceConnectionEndpoint>()

        // First pass: parse all endpoints
        for (i in 0 until linkEndpoints.length()) {
            val endpoint = linkEndpoints.optJSONObject(i) ?: continue
            val id = endpoint.optString("Id") ?: endpoint.optString("ObjUID") ?: endpoint.optString("Id") ?: continue
            val attachedTo = endpoint.optString("AttachedTo") ?: continue
            val pointsToUIDs = endpoint.optString("PointsToUIDs") ?: ""
            val linkEndpointType = endpoint.optInt("LinkEndpointType", 5)
            val attachedToType = endpoint.optInt("AttachedToType", 5)

            // Parse stable coordinates (base64 encoded)
            val stableULCorner = decodeBase64Point(endpoint.optString("StableULCorner"))
            val stableBRCorner = decodeBase64Point(endpoint.optString("StableBRCorner"))
            val pointingAngle = endpoint.optDouble("PointingAngle_whenUsedWithInk", 0.0)

            val endpointObj = when {
                attachedToType == 1 || attachedToType == 4 -> { // Document or Workspace Object
                    // Document source
                    val docId = attachedTo.takeIf { it.isNotBlank() } ?: continue
                    val anchorJson = JSONObject().apply {
                        put("pageIndex", 0)
                        put("text", "")
                        put("rectLeft", stableULCorner.x.toDouble())
                        put("rectTop", stableULCorner.y.toDouble())
                        put("rectRight", stableBRCorner.x.toDouble())
                        put("rectBottom", stableBRCorner.y.toDouble())
                    }
                    val sourceAnchor = decodeSourceAnchor(JSONObject().apply {
                        put("pageIndex", 0)
                        put("text", "")
                        put("rectLeft", stableULCorner.x.toDouble())
                        put("rectTop", stableULCorner.y.toDouble())
                        put("rectRight", stableBRCorner.x.toDouble())
                        put("rectBottom", stableBRCorner.y.toDouble())
                        put("startCharacter", 0)
                        put("endCharacter", 0)
                    }, DocumentId(attachedTo))
                    WorkspaceConnectionEndpoint.DocumentSource(
                        documentId = DocumentId(attachedTo),
                        sourceAnchor = SourceAnchor(
                            documentId = DocumentId(attachedTo),
                            pageIndex = 0,
                            range = TextRange(startCharacter = 0, endCharacter = 0),
                            selectedText = "",
                            rectangles = listOf(TextRect(
                                left = stableULCorner.x.toDouble(),
                                top = stableULCorner.y.toDouble(),
                                right = stableBRCorner.x.toDouble(),
                                bottom = stableBRCorner.y.toDouble()
                            ))
                        )
                    )
                }
                else -> {
                    // Workspace point
                    WorkspaceConnectionEndpoint.WorkspacePoint(
                        x = stableULCorner.x,
                        y = stableULCorner.y
                    )
                }
            }

            endpointMap[id] = endpointObj
        }

        // Second pass: create connections from PointsToUIDs
        for (i in 0 until linkEndpoints.length()) {
            val endpoint = linkEndpoints.optJSONObject(i) ?: continue
            val id = endpoint.optString("Id") ?: endpoint.optString("ObjUID") ?: endpoint.optString("Id") ?: continue
            val pointsToUIDs = endpoint.optString("PointsToUIDs") ?: ""
            if (pointsToUIDs.isBlank()) continue

            val fromEndpoint = endpointMap[id] ?: continue
            val toUids = pointsToUIDs.split(",").map { it.trim() }.filter { it.isNotBlank() }

            for (toUid in toUids) {
                val toEndpoint = endpointMap[toUid] ?: continue
                val connectionType = ConnectionType.RELATED

                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = fromEndpoint,
                    to = toEndpoint,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    /**
     * Decodes a base64 encoded point from LiquidText
     * Format appears to be base64 encoded protobuf or custom binary format
     */
    private fun decodeBase64Point(base64: String): PointF {
        if (base64.isBlank()) return PointF(0f, 0f)
        try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            if (bytes.size >= 8) {
                val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val x = buffer.float
                val y = buffer.float
                return PointF(x, y)
            }
        } catch (e: Exception) {
            android.util.Log.w("LtprojImporter", "Failed to decode base64 point: $base64", e)
        }
        return PointF(0f, 0f)
    }

    /**
     * Parses InkLinks from Entities.json and creates connections
     */
    private fun parseInkLinks(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        android.util.Log.i(
            "LtprojImporter",
            "Found ${inkLinks.length()} InkLinks in ltproj"
        )

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val id = link.optString("Id") ?: link.optString("ObjUID") ?: link.optString("Id") ?: continue
            val end1 = link.optString("End1") ?: continue
            val end2 = link.optString("End2") ?: continue
            val inSurface = link.optString("InSurface") ?: ""

            val from = readLtprojEndpointFromInkLink(end1)
            val to = readLtprojEndpointFromInkLink(end2)

            if (from != null && to != null && from != to) {
                val connectionType = ConnectionType.RELATED
                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = from,
                    to = to,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    /**
     * Parses InkLink strokes from InkStrokeList (base64 encoded)
     */
    private fun parseInkLinkStrokes(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceStroke> {
        val strokes = ArrayList<PersistedWorkspaceStroke>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val inkStrokeList = link.optString("InkStrokeList") ?: ""
            if (inkStrokeList.isBlank()) continue

            try {
                val decoded = Base64.decode(inkStrokeList, Base64.DEFAULT)
                val json = String(decoded, Charsets.UTF_8)
                val strokesJson = JSONObject(json)

                val strokesArray = strokesJson.optJSONArray("strokes") ?: continue

                for (i in 0 until strokesArray.length()) {
                    val strokeJson = strokesArray.optJSONObject(i) ?: continue
                    val pointsJson = strokeJson.optJSONArray("points") ?: continue

                    val points = ArrayList<StrokePoint>(pointsJson.length())
                    for (pointIndex in 0 until pointsJson.length()) {
                        val point = pointsJson.optJSONObject(pointIndex) ?: continue
                        val x = point.optDouble("x", Double.NaN)
                        val y = point.optDouble("y", Double.NaN)
                        if (!x.isFinite() || !y.isFinite()) continue
                        points += StrokePoint(
                            x = x.toFloat(),
                            y = y.toFloat(),
                            pressure = DEFAULT_PRESSURE,
                            timestampNanos = 0L
                        )
                    }

                    if (points.isNotEmpty()) {
                        strokes += PersistedWorkspaceStroke(
                            id = StrokeId.new(),
                            points = points,
                            tool = InkTool.PEN,
                            width = NATIVE_PEN_WIDTH,
                            opacity = NATIVE_PEN_OPACITY,
                            colorArgb = 0xFF0000FF.toInt(), // Default red color
                            coordinateSpace = AnnotationSpace.WORKSPACE
                        )
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("LtprojImporter", "Failed to parse InkLink strokes", e)
            }
        }

        return strokes
    }

    /**
     * Parses InkLink connections from Entities.json
     */
    private fun parseInkLinkConnections(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val end1 = link.optString("End1") ?: continue
            val end2 = link.optString("End2") ?: continue

            val from = readLtprojEndpointFromInkLink(link.optString("End1"))
            val to = readLtprojEndpointFromInkLink(link.optString("End2"))

            if (from != null && to != null && from != to) {
                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = from,
                    to = to,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    private fun readLtprojEndpointFromInkLink(uid: String): WorkspaceConnectionEndpoint? {
        return WorkspaceConnectionEndpoint.WorkspaceObject(
            objectId = WorkspaceObjectId(uid)
        )
    }

    /**
     * Parses LinkEndpoints from Entities.json and creates connections
     * LinkEndpoints define connection endpoints with stable coordinates
     */
    private fun parseLinkEndpoints(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val linkEndpoints = entitiesJson.optJSONArray("LinkEndpoints")
        if (linkEndpoints == null) return emptyList()

        android.util.Log.i(
            "LtprojImporter",
            "Found ${linkEndpoints.length()} LinkEndpoints in ltproj"
        )

        val endpointMap = mutableMapOf<String, WorkspaceConnectionEndpoint>()

        // First pass: parse all endpoints
        for (i in 0 until linkEndpoints.length()) {
            val endpoint = linkEndpoints.optJSONObject(i) ?: continue
            val id = endpoint.optString("Id") ?: endpoint.optString("ObjUID") ?: endpoint.optString("Id") ?: continue
            val attachedTo = endpoint.optString("AttachedTo") ?: continue
            val pointsToUIDs = endpoint.optString("PointsToUIDs") ?: ""
            val linkEndpointType = endpoint.optInt("LinkEndpointType", 5)
            val attachedToType = endpoint.optInt("AttachedToType", 5)

            // Parse stable coordinates (base64 encoded)
            val stableULCorner = decodeBase64Point(endpoint.optString("StableULCorner"))
            val stableBRCorner = decodeBase64Point(endpoint.optString("StableBRCorner"))
            val pointingAngle = endpoint.optDouble("PointingAngle_whenUsedWithInk", 0.0)

            val endpointObj = when {
                attachedToType == 1 || attachedToType == 4 -> { // Document or Workspace Object
                    // Document source
                    val docId = attachedTo.takeIf { it.isNotBlank() } ?: continue
                    val anchorJson = JSONObject().apply {
                        put("pageIndex", 0)
                        put("text", "")
                        put("rectLeft", stableULCorner.x.toDouble())
                        put("rectTop", stableULCorner.y.toDouble())
                        put("rectRight", stableBRCorner.x.toDouble())
                        put("rectBottom", stableBRCorner.y.toDouble())
                    }
                    val sourceAnchor = decodeSourceAnchor(JSONObject().apply {
                        put("pageIndex", 0)
                        put("text", "")
                        put("rectLeft", stableULCorner.x.toDouble())
                        put("rectTop", stableULCorner.y.toDouble())
                        put("rectRight", stableBRCorner.x.toDouble())
                        put("rectBottom", stableBRCorner.y.toDouble())
                        put("startCharacter", 0)
                        put("endCharacter", 0)
                    }, DocumentId(attachedTo))
                    WorkspaceConnectionEndpoint.DocumentSource(
                        documentId = DocumentId(attachedTo),
                        sourceAnchor = SourceAnchor(
                            documentId = DocumentId(attachedTo),
                            pageIndex = 0,
                            range = TextRange(startCharacter = 0, endCharacter = 0),
                            selectedText = "",
                            rectangles = listOf(TextRect(
                                left = stableULCorner.x.toDouble(),
                                top = stableULCorner.y.toDouble(),
                                right = stableBRCorner.x.toDouble(),
                                bottom = stableBRCorner.y.toDouble()
                            ))
                        )
                    )
                }
                else -> {
                    // Workspace point
                    WorkspaceConnectionEndpoint.WorkspacePoint(
                        x = stableULCorner.x,
                        y = stableULCorner.y
                    )
                }
            }

            endpointMap[id] = endpointObj
        }

        // Second pass: create connections from PointsToUIDs
        for (i in 0 until linkEndpoints.length()) {
            val endpoint = linkEndpoints.optJSONObject(i) ?: continue
            val id = endpoint.optString("Id") ?: endpoint.optString("ObjUID") ?: endpoint.optString("Id") ?: continue
            val pointsToUIDs = endpoint.optString("PointsToUIDs") ?: ""
            if (pointsToUIDs.isBlank()) continue

            val fromEndpoint = endpointMap[id] ?: continue
            val toUids = pointsToUIDs.split(",").map { it.trim() }.filter { it.isNotBlank() }

            for (toUid in toUids) {
                val toEndpoint = endpointMap[toUid] ?: continue
                val connectionType = ConnectionType.RELATED

                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = fromEndpoint,
                    to = toEndpoint,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    /**
     * Decodes a base64 encoded point from LiquidText
     * Format appears to be base64 encoded protobuf or custom binary format
     */
    private fun decodeBase64Point(base64: String): PointF {
        if (base64.isBlank()) return PointF(0f, 0f)
        try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            if (bytes.size >= 8) {
                val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val x = buffer.float
                val y = buffer.float
                return PointF(x, y)
            }
        } catch (e: Exception) {
            android.util.Log.w("LtprojImporter", "Failed to decode base64 point: $base64", e)
        }
        return PointF(0f, 0f)
    }

    /**
     * Parses InkLinks from Entities.json and creates connections
     */
    private fun parseInkLinks(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        android.util.Log.i(
            "LtprojImporter",
            "Found ${inkLinks.length()} InkLinks in ltproj"
        )

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val id = link.optString("Id") ?: link.optString("ObjUID") ?: link.optString("Id") ?: continue
            val end1 = link.optString("End1") ?: continue
            val end2 = link.optString("End2") ?: continue
            val inSurface = link.optString("InSurface") ?: ""

            val from = readLtprojEndpointFromInkLink(end1)
            val to = readLtprojEndpointFromInkLink(end2)

            if (from != null && to != null && from != to) {
                val connectionType = ConnectionType.RELATED
                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = from,
                    to = to,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    /**
     * Parses InkLink strokes from InkStrokeList (base64 encoded)
     */
    private fun parseInkLinkStrokes(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceStroke> {
        val strokes = ArrayList<PersistedWorkspaceStroke>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val inkStrokeList = link.optString("InkStrokeList") ?: ""
            if (inkStrokeList.isBlank()) continue

            try {
                val decoded = Base64.decode(inkStrokeList, Base64.DEFAULT)
                val json = String(decoded, Charsets.UTF_8)
                val strokesJson = JSONObject(json)

                val strokesArray = strokesJson.optJSONArray("strokes") ?: continue

                for (i in 0 until strokesArray.length()) {
                    val strokeJson = strokesArray.optJSONObject(i) ?: continue
                    val pointsJson = strokeJson.optJSONArray("points") ?: continue

                    val points = ArrayList<StrokePoint>(pointsJson.length())
                    for (pointIndex in 0 until pointsJson.length()) {
                        val point = pointsJson.optJSONObject(pointIndex) ?: continue
                        val x = point.optDouble("x", Double.NaN)
                        val y = point.optDouble("y", Double.NaN)
                        if (!x.isFinite() || !y.isFinite()) continue
                        points += StrokePoint(
                            x = x.toFloat(),
                            y = y.toFloat(),
                            pressure = DEFAULT_PRESSURE,
                            timestampNanos = 0L
                        )
                    }

                    if (points.isNotEmpty()) {
                        strokes += PersistedWorkspaceStroke(
                            id = StrokeId.new(),
                            points = points,
                            tool = InkTool.PEN,
                            width = NATIVE_PEN_WIDTH,
                            opacity = NATIVE_PEN_OPACITY,
                            colorArgb = 0xFF0000FF.toInt(), // Default red color
                            coordinateSpace = AnnotationSpace.WORKSPACE
                        )
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("LtprojImporter", "Failed to parse InkLink strokes", e)
            }
        }

        return strokes
    }

    /**
     * Parses InkLink connections from Entities.json
     */
    private fun parseInkLinkConnections(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val end1 = link.optString("End1") ?: continue
            val end2 = link.optString("End2") ?: continue

            val from = readLtprojEndpointFromInkLink(link.optString("End1"))
            val to = readLtprojEndpointFromInkLink(link.optString("End2"))

            if (from != null && to != null && from != to) {
                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = from,
                    to = to,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    private fun readLtprojEndpointFromInkLink(uid: String): WorkspaceConnectionEndpoint? {
        return WorkspaceConnectionEndpoint.WorkspaceObject(
            objectId = WorkspaceObjectId(uid)
        )
    }

    /**
     * Parses LinkEndpoints from Entities.json and creates connections
     * LinkEndpoints define connection endpoints with stable coordinates
     */
    private fun parseLinkEndpoints(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val linkEndpoints = entitiesJson.optJSONArray("LinkEndpoints")
        if (linkEndpoints == null) return emptyList()

        android.util.Log.i(
            "LtprojImporter",
            "Found ${linkEndpoints.length()} LinkEndpoints in ltproj"
        )

        val endpointMap = mutableMapOf<String, WorkspaceConnectionEndpoint>()

        // First pass: parse all endpoints
        for (i in 0 until linkEndpoints.length()) {
            val endpoint = linkEndpoints.optJSONObject(i) ?: continue
            val id = endpoint.optString("Id") ?: endpoint.optString("ObjUID") ?: endpoint.optString("Id") ?: continue
            val attachedTo = endpoint.optString("AttachedTo") ?: continue
            val pointsToUIDs = endpoint.optString("PointsToUIDs") ?: ""
            val linkEndpointType = endpoint.optInt("LinkEndpointType", 5)
            val attachedToType = endpoint.optInt("AttachedToType", 5)

            // Parse stable coordinates (base64 encoded)
            val stableULCorner = decodeBase64Point(endpoint.optString("StableULCorner"))
            val stableBRCorner = decodeBase64Point(endpoint.optString("StableBRCorner"))
            val pointingAngle = endpoint.optDouble("PointingAngle_whenUsedWithInk", 0.0)

            val endpointObj = when {
                attachedToType == 1 || attachedToType == 4 -> { // Document or Workspace Object
                    // Document source
                    val docId = attachedTo.takeIf { it.isNotBlank() } ?: continue
                    val anchorJson = JSONObject().apply {
                        put("pageIndex", 0)
                        put("text", "")
                        put("rectLeft", stableULCorner.x.toDouble())
                        put("rectTop", stableULCorner.y.toDouble())
                        put("rectRight", stableBRCorner.x.toDouble())
                        put("rectBottom", stableBRCorner.y.toDouble())
                    }
                    val sourceAnchor = decodeSourceAnchor(JSONObject().apply {
                        put("pageIndex", 0)
                        put("text", "")
                        put("rectLeft", stableULCorner.x.toDouble())
                        put("rectTop", stableULCorner.y.toDouble())
                        put("rectRight", stableBRCorner.x.toDouble())
                        put("rectBottom", stableBRCorner.y.toDouble())
                        put("startCharacter", 0)
                        put("endCharacter", 0)
                    }, DocumentId(attachedTo))
                    WorkspaceConnectionEndpoint.DocumentSource(
                        documentId = DocumentId(attachedTo),
                        sourceAnchor = SourceAnchor(
                            documentId = DocumentId(attachedTo),
                            pageIndex = 0,
                            range = TextRange(startCharacter = 0, endCharacter = 0),
                            selectedText = "",
                            rectangles = listOf(TextRect(
                                left = stableULCorner.x.toDouble(),
                                top = stableULCorner.y.toDouble(),
                                right = stableBRCorner.x.toDouble(),
                                bottom = stableBRCorner.y.toDouble()
                            ))
                        )
                    )
                }
                else -> {
                    // Workspace point
                    WorkspaceConnectionEndpoint.WorkspacePoint(
                        x = stableULCorner.x,
                        y = stableULCorner.y
                    )
                }
            }

            endpointMap[id] = endpointObj
        }

        // Second pass: create connections from PointsToUIDs
        for (i in 0 until linkEndpoints.length()) {
            val endpoint = linkEndpoints.optJSONObject(i) ?: continue
            val id = endpoint.optString("Id") ?: endpoint.optString("ObjUID") ?: endpoint.optString("Id") ?: continue
            val pointsToUIDs = endpoint.optString("PointsToUIDs") ?: ""
            if (pointsToUIDs.isBlank()) continue

            val fromEndpoint = endpointMap[id] ?: continue
            val toUids = pointsToUIDs.split(",").map { it.trim() }.filter { it.isNotBlank() }

            for (toUid in toUids) {
                val toEndpoint = endpointMap[toUid] ?: continue
                val connectionType = ConnectionType.RELATED

                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = fromEndpoint,
                    to = toEndpoint,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    /**
     * Decodes a base64 encoded point from LiquidText
     * Format appears to be base64 encoded protobuf or custom binary format
     */
    private fun decodeBase64Point(base64: String): PointF {
        if (base64.isBlank()) return PointF(0f, 0f)
        try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            if (bytes.size >= 8) {
                val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val x = buffer.float
                val y = buffer.float
                return PointF(x, y)
            }
        } catch (e: Exception) {
            android.util.Log.w("LtprojImporter", "Failed to decode base64 point: $base64", e)
        }
        return PointF(0f, 0f)
    }

    /**
     * Parses InkLinks from Entities.json and creates connections
     */
    private fun parseInkLinks(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        android.util.Log.i(
            "LtprojImporter",
            "Found ${inkLinks.length()} InkLinks in ltproj"
        )

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val id = link.optString("Id") ?: link.optString("ObjUID") ?: link.optString("Id") ?: continue
            val end1 = link.optString("End1") ?: continue
            val end2 = link.optString("End2") ?: continue
            val inSurface = link.optString("InSurface") ?: ""

            val from = readLtprojEndpointFromInkLink(end1)
            val to = readLtprojEndpointFromInkLink(end2)

            if (from != null && to != null && from != to) {
                val connectionType = ConnectionType.RELATED
                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = from,
                    to = to,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    /**
     * Parses InkLink strokes from InkStrokeList (base64 encoded)
     */
    private fun parseInkLinkStrokes(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceStroke> {
        val strokes = ArrayList<PersistedWorkspaceStroke>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val inkStrokeList = link.optString("InkStrokeList") ?: ""
            if (inkStrokeList.isBlank()) continue

            try {
                val decoded = Base64.decode(inkStrokeList, Base64.DEFAULT)
                val json = String(decoded, Charsets.UTF_8)
                val strokesJson = JSONObject(json)

                val strokesArray = strokesJson.optJSONArray("strokes") ?: continue

                for (i in 0 until strokesArray.length()) {
                    val strokeJson = strokesArray.optJSONObject(i) ?: continue
                    val pointsJson = strokeJson.optJSONArray("points") ?: continue

                    val points = ArrayList<StrokePoint>(pointsJson.length())
                    for (pointIndex in 0 until pointsJson.length()) {
                        val point = pointsJson.optJSONObject(pointIndex) ?: continue
                        val x = point.optDouble("x", Double.NaN)
                        val y = point.optDouble("y", Double.NaN)
                        if (!x.isFinite() || !y.isFinite()) continue
                        points += StrokePoint(
                            x = x.toFloat(),
                            y = y.toFloat(),
                            pressure = DEFAULT_PRESSURE,
                            timestampNanos = 0L
                        )
                    }

                    if (points.isNotEmpty()) {
                        strokes += PersistedWorkspaceStroke(
                            id = StrokeId.new(),
                            points = points,
                            tool = InkTool.PEN,
                            width = NATIVE_PEN_WIDTH,
                            opacity = NATIVE_PEN_OPACITY,
                            colorArgb = 0xFF0000FF.toInt(), // Default red color
                            coordinateSpace = AnnotationSpace.WORKSPACE
                        )
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("LtprojImporter", "Failed to parse InkLink strokes", e)
            }
        }

        return strokes
    }

    /**
     * Parses InkLink connections from Entities.json
     */
    private fun parseInkLinkConnections(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val end1 = link.optString("End1") ?: continue
            val end2 = link.optString("End2") ?: continue

            val from = readLtprojEndpointFromInkLink(link.optString("End1"))
            val to = readLtprojEndpointFromInkLink(link.optString("End2"))

            if (from != null && to != null && from != to) {
                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = from,
                    to = to,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    private fun readLtprojEndpointFromInkLink(uid: String): WorkspaceConnectionEndpoint? {
        return WorkspaceConnectionEndpoint.WorkspaceObject(
            objectId = WorkspaceObjectId(uid)
        )
    }

    /**
     * Parses LinkEndpoints from Entities.json and creates connections
     * LinkEndpoints define connection endpoints with stable coordinates
     */
    private fun parseLinkEndpoints(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val linkEndpoints = entitiesJson.optJSONArray("LinkEndpoints")
        if (linkEndpoints == null) return emptyList()

        android.util.Log.i(
            "LtprojImporter",
            "Found ${linkEndpoints.length()} LinkEndpoints in ltproj"
        )

        val endpointMap = mutableMapOf<String, WorkspaceConnectionEndpoint>()

        // First pass: parse all endpoints
        for (i in 0 until linkEndpoints.length()) {
            val endpoint = linkEndpoints.optJSONObject(i) ?: continue
            val id = endpoint.optString("Id") ?: endpoint.optString("ObjUID") ?: endpoint.optString("Id") ?: continue
            val attachedTo = endpoint.optString("AttachedTo") ?: continue
            val pointsToUIDs = endpoint.optString("PointsToUIDs") ?: ""
            val linkEndpointType = endpoint.optInt("LinkEndpointType", 5)
            val attachedToType = endpoint.optInt("AttachedToType", 5)

            // Parse stable coordinates (base64 encoded)
            val stableULCorner = decodeBase64Point(endpoint.optString("StableULCorner"))
            val stableBRCorner = decodeBase64Point(endpoint.optString("StableBRCorner"))
            val pointingAngle = endpoint.optDouble("PointingAngle_whenUsedWithInk", 0.0)

            val endpointObj = when {
                attachedToType == 1 || attachedToType == 4 -> { // Document or Workspace Object
                    // Document source
                    val docId = attachedTo.takeIf { it.isNotBlank() } ?: continue
                    val anchorJson = JSONObject().apply {
                        put("pageIndex", 0)
                        put("text", "")
                        put("rectLeft", stableULCorner.x.toDouble())
                        put("rectTop", stableULCorner.y.toDouble())
                        put("rectRight", stableBRCorner.x.toDouble())
                        put("rectBottom", stableBRCorner.y.toDouble())
                    }
                    val sourceAnchor = decodeSourceAnchor(JSONObject().apply {
                        put("pageIndex", 0)
                        put("text", "")
                        put("rectLeft", stableULCorner.x.toDouble())
                        put("rectTop", stableULCorner.y.toDouble())
                        put("rectRight", stableBRCorner.x.toDouble())
                        put("rectBottom", stableBRCorner.y.toDouble())
                        put("startCharacter", 0)
                        put("endCharacter", 0)
                    }, DocumentId(attachedTo))
                    WorkspaceConnectionEndpoint.DocumentSource(
                        documentId = DocumentId(attachedTo),
                        sourceAnchor = SourceAnchor(
                            documentId = DocumentId(attachedTo),
                            pageIndex = 0,
                            range = TextRange(startCharacter = 0, endCharacter = 0),
                            selectedText = "",
                            rectangles = listOf(TextRect(
                                left = stableULCorner.x.toDouble(),
                                top = stableULCorner.y.toDouble(),
                                right = stableBRCorner.x.toDouble(),
                                bottom = stableBRCorner.y.toDouble()
                            ))
                        )
                    )
                }
                else -> {
                    // Workspace point
                    WorkspaceConnectionEndpoint.WorkspacePoint(
                        x = stableULCorner.x,
                        y = stableULCorner.y
                    )
                }
            }

            endpointMap[id] = endpointObj
        }

        // Second pass: create connections from PointsToUIDs
        for (i in 0 until linkEndpoints.length()) {
            val endpoint = linkEndpoints.optJSONObject(i) ?: continue
            val id = endpoint.optString("Id") ?: endpoint.optString("ObjUID") ?: endpoint.optString("Id") ?: continue
            val pointsToUIDs = endpoint.optString("PointsToUIDs") ?: ""
            if (pointsToUIDs.isBlank()) continue

            val fromEndpoint = endpointMap[id] ?: continue
            val toUids = pointsToUIDs.split(",").map { it.trim() }.filter { it.isNotBlank() }

            for (toUid in toUids) {
                val toEndpoint = endpointMap[toUid] ?: continue
                val connectionType = ConnectionType.RELATED

                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = fromEndpoint,
                    to = toEndpoint,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    /**
     * Decodes a base64 encoded point from LiquidText
     * Format appears to be base64 encoded protobuf or custom binary format
     */
    private fun decodeBase64Point(base64: String): PointF {
        if (base64.isBlank()) return PointF(0f, 0f)
        try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            if (bytes.size >= 8) {
                val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val x = buffer.float
                val y = buffer.float
                return PointF(x, y)
            }
        } catch (e: Exception) {
            android.util.Log.w("LtprojImporter", "Failed to decode base64 point: $base64", e)
        }
        return PointF(0f, 0f)
    }

    /**
     * Parses InkLinks from Entities.json and creates connections
     */
    private fun parseInkLinks(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        android.util.Log.i(
            "LtprojImporter",
            "Found ${inkLinks.length()} InkLinks in ltproj"
        )

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val id = link.optString("Id") ?: link.optString("ObjUID") ?: link.optString("Id") ?: continue
            val end1 = link.optString("End1") ?: continue
            val end2 = link.optString("End2") ?: continue
            val inSurface = link.optString("InSurface") ?: ""

            val from = readLtprojEndpointFromInkLink(end1)
            val to = readLtprojEndpointFromInkLink(end2)

            if (from != null && to != null && from != to) {
                val connectionType = ConnectionType.RELATED
                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = from,
                    to = to,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    /**
     * Parses InkLink strokes from InkStrokeList (base64 encoded)
     */
    private fun parseInkLinkStrokes(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceStroke> {
        val strokes = ArrayList<PersistedWorkspaceStroke>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val inkStrokeList = link.optString("InkStrokeList") ?: ""
            if (inkStrokeList.isBlank()) continue

            try {
                val decoded = Base64.decode(inkStrokeList, Base64.DEFAULT)
                val json = String(decoded, Charsets.UTF_8)
                val strokesJson = JSONObject(json)

                val strokesArray = strokesJson.optJSONArray("strokes") ?: continue

                for (i in 0 until strokesArray.length()) {
                    val strokeJson = strokesArray.optJSONObject(i) ?: continue
                    val pointsJson = strokeJson.optJSONArray("points") ?: continue

                    val points = ArrayList<StrokePoint>(pointsJson.length())
                    for (pointIndex in 0 until pointsJson.length()) {
                        val point = pointsJson.optJSONObject(pointIndex) ?: continue
                        val x = point.optDouble("x", Double.NaN)
                        val y = point.optDouble("y", Double.NaN)
                        if (!x.isFinite() || !y.isFinite()) continue
                        points += StrokePoint(
                            x = x.toFloat(),
                            y = y.toFloat(),
                            pressure = DEFAULT_PRESSURE,
                            timestampNanos = 0L
                        )
                    }

                    if (points.isNotEmpty()) {
                        strokes += PersistedWorkspaceStroke(
                            id = StrokeId.new(),
                            points = points,
                            tool = InkTool.PEN,
                            width = NATIVE_PEN_WIDTH,
                            opacity = NATIVE_PEN_OPACITY,
                            colorArgb = 0xFF0000FF.toInt(), // Default red color
                            coordinateSpace = AnnotationSpace.WORKSPACE
                        )
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("LtprojImporter", "Failed to parse InkLink strokes", e)
            }
        }

        return strokes
    }

    /**
     * Parses InkLink connections from Entities.json
     */
    private fun parseInkLinkConnections(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val end1 = link.optString("End1") ?: continue
            val end2 = link.optString("End2") ?: continue

            val from = readLtprojEndpointFromInkLink(link.optString("End1"))
            val to = readLtprojEndpointFromInkLink(link.optString("End2"))

            if (from != null && to != null && from != to) {
                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = from,
                    to = to,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    private fun readLtprojEndpointFromInkLink(uid: String): WorkspaceConnectionEndpoint? {
        return WorkspaceConnectionEndpoint.WorkspaceObject(
            objectId = WorkspaceObjectId(uid)
        )
    }

    /**
     * Parses LinkEndpoints from Entities.json and creates connections
     * LinkEndpoints define connection endpoints with stable coordinates
     */
    private fun parseLinkEndpoints(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val linkEndpoints = entitiesJson.optJSONArray("LinkEndpoints")
        if (linkEndpoints == null) return emptyList()

        android.util.Log.i(
            "LtprojImporter",
            "Found ${linkEndpoints.length()} LinkEndpoints in ltproj"
        )

        val endpointMap = mutableMapOf<String, WorkspaceConnectionEndpoint>()

        // First pass: parse all endpoints
        for (i in 0 until linkEndpoints.length()) {
            val endpoint = linkEndpoints.optJSONObject(i) ?: continue
            val id = endpoint.optString("Id") ?: endpoint.optString("ObjUID") ?: endpoint.optString("Id") ?: continue
            val attachedTo = endpoint.optString("AttachedTo") ?: continue
            val pointsToUIDs = endpoint.optString("PointsToUIDs") ?: ""
            val linkEndpointType = endpoint.optInt("LinkEndpointType", 5)
            val attachedToType = endpoint.optInt("AttachedToType", 5)

            // Parse stable coordinates (base64 encoded)
            val stableULCorner = decodeBase64Point(endpoint.optString("StableULCorner"))
            val stableBRCorner = decodeBase64Point(endpoint.optString("StableBRCorner"))
            val pointingAngle = endpoint.optDouble("PointingAngle_whenUsedWithInk", 0.0)

            val endpointObj = when {
                attachedToType == 1 || attachedToType == 4 -> { // Document or Workspace Object
                    // Document source
                    val docId = attachedTo.takeIf { it.isNotBlank() } ?: continue
                    val anchorJson = JSONObject().apply {
                        put("pageIndex", 0)
                        put("text", "")
                        put("rectLeft", stableULCorner.x.toDouble())
                        put("rectTop", stableULCorner.y.toDouble())
                        put("rectRight", stableBRCorner.x.toDouble())
                        put("rectBottom", stableBRCorner.y.toDouble())
                    }
                    val sourceAnchor = decodeSourceAnchor(JSONObject().apply {
                        put("pageIndex", 0)
                        put("text", "")
                        put("rectLeft", stableULCorner.x.toDouble())
                        put("rectTop", stableULCorner.y.toDouble())
                        put("rectRight", stableBRCorner.x.toDouble())
                        put("rectBottom", stableBRCorner.y.toDouble())
                        put("startCharacter", 0)
                        put("endCharacter", 0)
                    }, DocumentId(attachedTo))
                    WorkspaceConnectionEndpoint.DocumentSource(
                        documentId = DocumentId(attachedTo),
                        sourceAnchor = SourceAnchor(
                            documentId = DocumentId(attachedTo),
                            pageIndex = 0,
                            range = TextRange(startCharacter = 0, endCharacter = 0),
                            selectedText = "",
                            rectangles = listOf(TextRect(
                                left = stableULCorner.x.toDouble(),
                                top = stableULCorner.y.toDouble(),
                                right = stableBRCorner.x.toDouble(),
                                bottom = stableBRCorner.y.toDouble()
                            ))
                        )
                    )
                }
                else -> {
                    // Workspace point
                    WorkspaceConnectionEndpoint.WorkspacePoint(
                        x = stableULCorner.x,
                        y = stableULCorner.y
                    )
                }
            }

            endpointMap[id] = endpointObj
        }

        // Second pass: create connections from PointsToUIDs
        for (i in 0 until linkEndpoints.length()) {
            val endpoint = linkEndpoints.optJSONObject(i) ?: continue
            val id = endpoint.optString("Id") ?: endpoint.optString("ObjUID") ?: endpoint.optString("Id") ?: continue
            val pointsToUIDs = endpoint.optString("PointsToUIDs") ?: ""
            if (pointsToUIDs.isBlank()) continue

            val fromEndpoint = endpointMap[id] ?: continue
            val toUids = pointsToUIDs.split(",").map { it.trim() }.filter { it.isNotBlank() }

            for (toUid in toUids) {
                val toEndpoint = endpointMap[toUid] ?: continue
                val connectionType = ConnectionType.RELATED

                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = fromEndpoint,
                    to = toEndpoint,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    /**
     * Decodes a base64 encoded point from LiquidText
     * Format appears to be base64 encoded protobuf or custom binary format
     */
    private fun decodeBase64Point(base64: String): PointF {
        if (base64.isBlank()) return PointF(0f, 0f)
        try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            if (bytes.size >= 8) {
                val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val x = buffer.float
                val y = buffer.float
                return PointF(x, y)
            }
        } catch (e: Exception) {
            android.util.Log.w("LtprojImporter", "Failed to decode base64 point: $base64", e)
        }
        return PointF(0f, 0f)
    }

    /**
     * Parses InkLinks from Entities.json and creates connections
     */
    private fun parseInkLinks(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        android.util.Log.i(
            "LtprojImporter",
            "Found ${inkLinks.length()} InkLinks in ltproj"
        )

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val id = link.optString("Id") ?: link.optString("ObjUID") ?: link.optString("Id") ?: continue
            val end1 = link.optString("End1") ?: continue
            val end2 = link.optString("End2") ?: continue
            val inSurface = link.optString("InSurface") ?: ""

            val from = readLtprojEndpointFromInkLink(end1)
            val to = readLtprojEndpointFromInkLink(end2)

            if (from != null && to != null && from != to) {
                val connectionType = ConnectionType.RELATED
                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = from,
                    to = to,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    /**
     * Parses InkLink strokes from InkStrokeList (base64 encoded)
     */
    private fun parseInkLinkStrokes(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceStroke> {
        val strokes = ArrayList<PersistedWorkspaceStroke>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val inkStrokeList = link.optString("InkStrokeList") ?: ""
            if (inkStrokeList.isBlank()) continue

            try {
                val decoded = Base64.decode(inkStrokeList, Base64.DEFAULT)
                val json = String(decoded, Charsets.UTF_8)
                val strokesJson = JSONObject(json)

                val strokesArray = strokesJson.optJSONArray("strokes") ?: continue

                for (i in 0 until strokesArray.length()) {
                    val strokeJson = strokesArray.optJSONObject(i) ?: continue
                    val pointsJson = strokeJson.optJSONArray("points") ?: continue

                    val points = ArrayList<StrokePoint>(pointsJson.length())
                    for (pointIndex in 0 until pointsJson.length()) {
                        val point = pointsJson.optJSONObject(pointIndex) ?: continue
                        val x = point.optDouble("x", Double.NaN)
                        val y = point.optDouble("y", Double.NaN)
                        if (!x.isFinite() || !y.isFinite()) continue
                        points += StrokePoint(
                            x = x.toFloat(),
                            y = y.toFloat(),
                            pressure = DEFAULT_PRESSURE,
                            timestampNanos = 0L
                        )
                    }

                    if (points.isNotEmpty()) {
                        strokes += PersistedWorkspaceStroke(
                            id = StrokeId.new(),
                            points = points,
                            tool = InkTool.PEN,
                            width = NATIVE_PEN_WIDTH,
                            opacity = NATIVE_PEN_OPACITY,
                            colorArgb = 0xFF0000FF.toInt(), // Default red color
                            coordinateSpace = AnnotationSpace.WORKSPACE
                        )
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("LtprojImporter", "Failed to parse InkLink strokes", e)
            }
        }

        return strokes
    }

    /**
     * Parses InkLink connections from Entities.json
     */
    private fun parseInkLinkConnections(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val inkLinks = entitiesJson.optJSONArray("InkLinks")
        if (inkLinks == null) return emptyList()

        for (i in 0 until inkLinks.length()) {
            val link = inkLinks.optJSONObject(i) ?: continue
            val end1 = link.optString("End1") ?: continue
            val end2 = link.optString("End2") ?: continue

            val from = readLtprojEndpointFromInkLink(link.optString("End1"))
            val to = readLtprojEndpointFromInkLink(link.optString("End2"))

            if (from != null && to != null && from != to) {
                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = from,
                    to = to,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    private fun readLtprojEndpointFromInkLink(uid: String): WorkspaceConnectionEndpoint? {
        return WorkspaceConnectionEndpoint.WorkspaceObject(
            objectId = WorkspaceObjectId(uid)
        )
    }

    /**
     * Parses LinkEndpoints from Entities.json and creates connections
     * LinkEndpoints define connection endpoints with stable coordinates
     */
    private fun parseLinkEndpoints(root: JSONObject, projectId: ProjectId): List<PersistedWorkspaceConnection> {
        val connections = ArrayList<PersistedWorkspaceConnection>()
        val entitiesJson = root.optJSONObject("Entities")
        if (entitiesJson == null) return emptyList()

        val linkEndpoints = entitiesJson.optJSONArray("LinkEndpoints")
        if (linkEndpoints == null) return emptyList()

        android.util.Log.i(
            "LtprojImporter",
            "Found ${linkEndpoints.length()} LinkEndpoints in ltproj"
        )

        val endpointMap = mutableMapOf<String, WorkspaceConnectionEndpoint>()

        // First pass: parse all endpoints
        for (i in 0 until linkEndpoints.length()) {
            val endpoint = linkEndpoints.optJSONObject(i) ?: continue
            val id = endpoint.optString("Id") ?: endpoint.optString("ObjUID") ?: endpoint.optString("Id") ?: continue
            val attachedTo = endpoint.optString("AttachedTo") ?: continue
            val pointsToUIDs = endpoint.optString("PointsToUIDs") ?: ""
            val linkEndpointType = endpoint.optInt("LinkEndpointType", 5)
            val attachedToType = endpoint.optInt("AttachedToType", 5)

            // Parse stable coordinates (base64 encoded)
            val stableULCorner = decodeBase64Point(endpoint.optString("StableULCorner"))
            val stableBRCorner = decodeBase64Point(endpoint.optString("StableBRCorner"))
            val pointingAngle = endpoint.optDouble("PointingAngle_whenUsedWithInk", 0.0)

            val endpointObj = when {
                attachedToType == 1 || attachedToType == 4 -> { // Document or Workspace Object
                    // Document source
                    val docId = attachedTo.takeIf { it.isNotBlank() } ?: continue
                    val anchorJson = JSONObject().apply {
                        put("pageIndex", 0)
                        put("text", "")
                        put("rectLeft", stableULCorner.x.toDouble())
                        put("rectTop", stableULCorner.y.toDouble())
                        put("rectRight", stableBRCorner.x.toDouble())
                        put("rectBottom", stableBRCorner.y.toDouble())
                    }
                    val sourceAnchor = decodeSourceAnchor(JSONObject().apply {
                        put("pageIndex", 0)
                        put("text", "")
                        put("rectLeft", stableULCorner.x.toDouble())
                        put("rectTop", stableULCorner.y.toDouble())
                        put("rectRight", stableBRCorner.x.toDouble())
                        put("rectBottom", stableBRCorner.y.toDouble())
                        put("startCharacter", 0)
                        put("endCharacter", 0)
                    }, DocumentId(attachedTo))
                    WorkspaceConnectionEndpoint.DocumentSource(
                        documentId = DocumentId(attachedTo),
                        sourceAnchor = SourceAnchor(
                            documentId = DocumentId(attachedTo),
                            pageIndex = 0,
                            range = TextRange(startCharacter = 0, endCharacter = 0),
                            selectedText = "",
                            rectangles = listOf(TextRect(
                                left = stableULCorner.x.toDouble(),
                                top = stableULCorner.y.toDouble(),
                                right = stableBRCorner.x.toDouble(),
                                bottom = stableBRCorner.y.toDouble()
                            ))
                        )
                    )
                }
                else -> {
                    // Workspace point
                    WorkspaceConnectionEndpoint.WorkspacePoint(
                        x = stableULCorner.x,
                        y = stableULCorner.y
                    )
                }
            }

            endpointMap[id] = endpointObj
        }

        // Second pass: create connections from PointsToUIDs
        for (i in 0 until linkEndpoints.length()) {
            val endpoint = linkEndpoints.optJSONObject(i) ?: continue
            val id = endpoint.optString("Id") ?: endpoint.optString("ObjUID") ?: endpoint.optString("Id") ?: continue
            val pointsToUIDs = endpoint.optString("PointsToUIDs") ?: ""
            if (pointsToUIDs.isBlank()) continue

            val fromEndpoint = endpointMap[id] ?: continue
            val toUids = pointsToUIDs.split(",").map { it.trim() }.filter { it.isNotBlank() }

            for (toUid in toUids) {
                val toEndpoint = endpointMap[toUid] ?: continue
                val connectionType = ConnectionType.RELATED

                connections += PersistedWorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    from = fromEndpoint,
                    to = toEndpoint,
                    type = ConnectionType.RELATED
                )
            }
        }

        return connections
    }

    /**
     * Decodes a base64 encoded point from LiquidText
     * Format appears to be base64 encoded protobuf or custom binary format
     */
    private fun decodeBase64Point(base64: String): PointF {
        if (base64.isBlank()) return PointF(0f, 0f)
        try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            if (bytes.size >= 8) {
                val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val x = buffer.float
                val y = buffer.float
                return PointF(x, y)
            }
        } catch (e: Exception) {
            android.util.Log.w("LtprojImporter", "Failed to decode base64 point: $base64", e)
        }
        return PointF(0f, 0f)
    }
}