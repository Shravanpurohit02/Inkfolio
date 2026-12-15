package com.smartnotes.documentworkspace.importer

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Extracts annotation records from a LiquidText v2 archive into a loss-aware sidecar.
 * Original archive bytes remain authoritative. Unknown fields and original entities are
 * retained in the archive; this sidecar contains only decoded values whose wire format
 * has been validated. Coordinates intentionally retain their source-space labels.
 */
internal object LtprojAnnotationDecoder {
    private const val MAX_INK_BLOB_BYTES = 16L * 1024L * 1024L
    private const val MAX_TOTAL_INK_BYTES = 128L * 1024L * 1024L
    private const val MAX_DECODED_STROKES = 100_000
    private const val MAX_DECODED_POINTS = 500_000
    private const val MAX_LINK_PAYLOAD_CHARS = 4 * 1024 * 1024
    private const val MAX_TOTAL_LINK_PAYLOAD_CHARS = 16 * 1024 * 1024
    private const val MAX_LINK_POINTS = 100_000
    data class Result(
        val manifest: JSONObject,
        val highlightCount: Int,
        val decodedStrokeCount: Int,
        val decodedPointCount: Int,
        val inkLinkCount: Int,
        val unresolvedInkArchiveCount: Int
    )

    fun decode(zip: ZipFile, entities: JSONObject, blobEntries: Map<String, java.util.zip.ZipEntry>): Result {
        val surfaces = entities.optJSONArray("InkSurfaces") ?: JSONArray()
        val subArchives = entities.optJSONArray("InkSubArchives") ?: JSONArray()
        val documents = entities.optJSONArray("Documents") ?: JSONArray()
        val workspacePages = entities.optJSONArray("WorkspacePages") ?: JSONArray()
        val surfaceById = mutableMapOf<String, JSONObject>()
        for (i in 0 until surfaces.length()) surfaces.optJSONObject(i)?.let { surfaceById[it.optString("Id")] = it }
        val documentById = mutableMapOf<String, JSONObject>()
        for (i in 0 until documents.length()) documents.optJSONObject(i)?.let { documentById[it.optString("Id")] = it }
        val workspaceIds = (0 until workspacePages.length()).mapNotNull { workspacePages.optJSONObject(it)?.optString("Id") }.toSet()

        val highlightsOut = JSONArray()
        val highlights = entities.optJSONArray("Highlights") ?: JSONArray()
        for (i in 0 until highlights.length()) {
            val h = highlights.optJSONObject(i) ?: continue
            val ul = decodePoint(h.optString("StableULCorner"))
            val br = decodePoint(h.optString("StableBRCorner"))
            val cache = decodeCachedRect(h.optString("StableRectangleCache"))
            val color = decodeArgb(h.optString("Color"))
            val attachedId = h.optString("AttachedTo")
            val targetDoc = documentById[attachedId]
            val out = JSONObject()
                .put("liquidTextId", h.optString("Id"))
                .put("attachedToId", attachedId)
                .put("attachedToType", h.optInt("AttachedToType", -1))
                .put("documentTitle", targetDoc?.optString("Title", "") ?: "")
                .put("highlightType", h.optInt("HighlightType", -1))
                .put("colorArgb", color ?: JSONObject.NULL)
                .put("upperLeft", pointJson(ul))
                .put("lowerRight", pointJson(br))
                .put("cachedRectangle", cache ?: JSONObject.NULL)
                .put("coordinateSpace", "LIQUIDTEXT_DOCUMENT_COORDINATES_UNVERIFIED")
            highlightsOut.put(out)
        }

        val strokesOut = JSONArray()
        var pointCount = 0
        var totalInkBytes = 0L
        var unresolved = 0
        for (i in 0 until subArchives.length()) {
            val sub = subArchives.optJSONObject(i) ?: continue
            val objUid = sub.optString("ObjUID").lowercase(Locale.ROOT)
            val blobPrefix = "blobs/fobjz$objUid"
            val entry = blobEntries[blobPrefix] ?: blobEntries.entries.firstOrNull { it.key.startsWith(blobPrefix) }?.value
            if (entry == null) { unresolved++; continue }
            val decoded = try {
                val blob = readEntryLimited(zip, entry, MAX_INK_BLOB_BYTES)
                if (totalInkBytes > MAX_TOTAL_INK_BYTES - blob.size) {
                    unresolved++
                    continue
                }
                totalInkBytes += blob.size
                val parsed = LtprojInkStrokeDecoder.decodeBlob(blob)
                val decodedPoints = parsed.sumOf { it.points.size }
                if (
                    strokesOut.length() + parsed.size > MAX_DECODED_STROKES ||
                    pointCount + decodedPoints > MAX_DECODED_POINTS
                ) {
                    unresolved++
                    continue
                }
                parsed
            } catch (_: Exception) {
                unresolved++
                continue
            }
            val surfaceId = sub.optString("ParentInkSurface")
            val surface = surfaceById[surfaceId]
            val attachedTo = surface?.optString("AttachedTo", "") ?: ""
            val document = documentById[attachedTo]
            val pageIndex = surface?.optInt("OptionalPageIndex", -1) ?: -1
            val space = when {
                document != null && pageIndex >= 0 -> "DOCUMENT_PAGE_NORMALIZED_CANDIDATE"
                document != null -> "DOCUMENT_LEVEL_UNRESOLVED"
                attachedTo in workspaceIds -> "WORKSPACE_COORDINATES"
                else -> "UNKNOWN_COORDINATE_SPACE"
            }
            decoded.forEach { stroke ->
                pointCount += stroke.points.size
                val points = JSONArray()
                stroke.points.forEach { p -> points.put(JSONObject().put("x", p.x).put("y", p.y)) }
                val bounds = JSONObject.NULL.let {
                    stroke.bounds?.let { b -> JSONObject().put("first", pointJson(b.first)).put("second", pointJson(b.second)) } ?: it
                }
                strokesOut.put(JSONObject()
                    .put("subArchiveId", sub.optString("Id"))
                    .put("parentSurfaceId", surfaceId)
                    .put("attachedToId", attachedTo)
                    .put("documentTitle", document?.optString("Title", "") ?: "")
                    .put("pageIndex", pageIndex)
                    .put("coordinateSpace", space)
                    .put("strokeIndex", stroke.index)
                    .put("colorArgb", stroke.color?.toAndroidColorInt() ?: JSONObject.NULL)
                    .put("sourceColorPacked", stroke.color?.packedValue ?: JSONObject.NULL)
                    .put("bounds", bounds)
                    .put("points", points)
                    .put("opaqueFields", JSONArray().also { fields -> stroke.opaqueFields.forEach { f -> fields.put(JSONObject().put("number", f.number).put("wireType", f.wireType).put("varintValue", f.varintValue ?: JSONObject.NULL).put("bytesBase64", f.bytes?.let { Base64.encodeToString(it, Base64.NO_WRAP) } ?: JSONObject.NULL)) } })
                )
            }
        }

        val linksOut = JSONArray()
        val links = entities.optJSONArray("InkLinks") ?: JSONArray()
        var totalLinkPayloadChars = 0
        var totalLinkPoints = 0
        var unresolvedInkLinks = 0
        for (i in 0 until links.length()) {
            val link = links.optJSONObject(i) ?: continue
            val ends = JSONArray()
            for (endKey in listOf("End1", "End2")) {
                val endpointId = link.optString(endKey)
                val endpoint = findById(entities.optJSONArray("LinkEndpoints"), endpointId)
                ends.put(JSONObject().put("endpointId", endpointId)
                    .put("attachedTo", endpoint?.optString("AttachedTo", "") ?: "")
                    .put("attachedToType", endpoint?.optInt("AttachedToType", -1) ?: -1)
                    .put("endpointType", endpoint?.optInt("LinkEndpointType", -1) ?: -1)
                    .put("pointsToUids", endpoint?.optString("PointsToUIDs", "") ?: "")
                    .put("upperLeft", endpoint?.let { pointJson(decodePoint(it.optString("StableULCorner"))) } ?: JSONObject.NULL)
                    .put("lowerRight", endpoint?.let { pointJson(decodePoint(it.optString("StableBRCorner"))) } ?: JSONObject.NULL))
            }
            val encodedStrokes = link.optString("InkStrokeList")
            val decodedLinkStrokes = try {
                require(encodedStrokes.length <= MAX_LINK_PAYLOAD_CHARS)
                require(
                    totalLinkPayloadChars <=
                        MAX_TOTAL_LINK_PAYLOAD_CHARS - encodedStrokes.length
                )
                totalLinkPayloadChars += encodedStrokes.length
                val parsed = LtprojInkStrokeDecoder.decodeBase64InkStrokeList(
                    encodedStrokes
                )
                val parsedPoints = parsed.sumOf { it.points.size }
                require(totalLinkPoints <= MAX_LINK_POINTS - parsedPoints)
                totalLinkPoints += parsedPoints
                JSONArray().also { arr ->
                    parsed.forEach { stroke ->
                        arr.put(
                            JSONObject()
                                .put("colorArgb", stroke.color?.toAndroidColorInt() ?: JSONObject.NULL)
                                .put("sourceColorPacked", stroke.color?.packedValue ?: JSONObject.NULL)
                                .put("points", JSONArray().also { pts ->
                                    stroke.points.forEach { point ->
                                        pts.put(
                                            JSONObject()
                                                .put("x", point.x)
                                                .put("y", point.y)
                                        )
                                    }
                                })
                        )
                    }
                }
            } catch (_: Exception) {
                unresolvedInkLinks++
                JSONArray()
            }
            linksOut.put(
                JSONObject()
                    .put("liquidTextId", link.optString("Id"))
                    .put("lineWidth", link.optDouble("LineWidth", 2.5))
                    .put("isSelected", link.optBoolean("IsSelected", false))
                    .put("endpoints", ends)
                    .put("decodedStrokes", decodedLinkStrokes)
            )
        }

        // Preserve the source entity graph needed for a future native workspace
        // reconstruction. Binary previews and encoded InkStrokeList payloads remain
        // authoritative in original.ltproj; link geometry is already decoded above.
        // Keeping ViewState, PageConfiguration, IDs, attachment relationships, and
        // all other scalar metadata here avoids guessing at undocumented semantics.
        val sourceEntities = JSONObject()
        val sourceEntityCounts = JSONObject()
        val entityNames = entities.keys()
        while (entityNames.hasNext()) {
            val entityName = entityNames.next()
            val sourceArray = entities.optJSONArray(entityName) ?: continue
            sourceEntityCounts.put(entityName, sourceArray.length())
            val preservedArray = JSONArray()
            for (entityIndex in 0 until sourceArray.length()) {
                val sourceRecord = sourceArray.optJSONObject(entityIndex) ?: continue
                val preservedRecord = JSONObject(sourceRecord.toString())
                // These fields can be large and/or contain opaque binary payloads.
                // The original archive is retained byte-for-byte; decoded link paths
                // are in inkLinks above, and previews are not needed for reconstruction.
                preservedRecord.remove("PreviewImage")
                preservedRecord.remove("InkStrokeList")
                preservedArray.put(preservedRecord)
            }
            sourceEntities.put(entityName, preservedArray)
        }

        val manifest = JSONObject()
            .put("format", "LiquidText .ltproj annotation sidecar")
            .put("formatVersion", 3)
            .put("sourceCoordinatePolicy", "Coordinates are preserved in source space. Workspace-page ink is stored as original X/Y page coordinates; PageConfiguration dimensions are retained verbatim and interpreted by the native restorer using the validated height/width field order. No speculative ViewState transform is applied.")
            .put("sourceEntityPolicy", "sourceEntities preserves entity records and relationships except PreviewImage and encoded InkStrokeList payloads. The original .ltproj archive remains authoritative for every source byte.")
            .put("sourceEntityCounts", sourceEntityCounts)
            .put("sourceEntities", sourceEntities)
            .put("highlights", highlightsOut)
            .put("inkStrokes", strokesOut)
            .put("inkLinks", linksOut)
            .put("counts", JSONObject().put("highlights", highlightsOut.length()).put("inkSurfaces", surfaces.length()).put("inkSubArchives", subArchives.length()).put("decodedStrokes", strokesOut.length()).put("decodedPoints", pointCount).put("inkLinks", linksOut.length()).put("unresolvedInkArchives", unresolved)
                .put("unresolvedInkLinks", unresolvedInkLinks))
        return Result(manifest, highlightsOut.length(), strokesOut.length(), pointCount, linksOut.length(), unresolved)
    }

    private fun readEntryLimited(zip: ZipFile, entry: java.util.zip.ZipEntry, limit: Long): ByteArray {
        require(entry.size <= limit) { "Ink subarchive exceeds the $limit-byte safety limit." }
        return zip.getInputStream(entry).use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                require(total <= limit - read) { "Ink subarchive exceeds the $limit-byte safety limit." }
                output.write(buffer, 0, read)
                total += read
            }
            output.toByteArray()
        }
    }

    private fun findById(array: JSONArray?, id: String): JSONObject? {
        if (array == null) return null
        for (i in 0 until array.length()) array.optJSONObject(i)?.let { if (it.optString("Id") == id) return it }
        return null
    }

    private fun decodeArgb(value: String): Long? = try {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        if (bytes.size != 5 || bytes[0].toInt() != 0x0d) null
        else ByteBuffer.wrap(bytes, 1, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
    } catch (_: Exception) { null }

    private fun decodePoint(value: String): LtprojInkStrokeDecoder.Point? = try {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        val fields = readFields(bytes)
        val x = fields.firstOrNull { it.first == 1 && it.second == 1 }?.third?.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).double }
        val y = fields.firstOrNull { it.first == 2 && it.second == 1 }?.third?.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).double }
        if (x != null && y != null && x.isFinite() && y.isFinite()) LtprojInkStrokeDecoder.Point(x, y) else null
    } catch (_: Exception) { null }

    private fun decodeCachedRect(value: String): JSONObject? = try {
        val root = readFields(Base64.decode(value, Base64.DEFAULT))
        val nested = root.filter { it.first == 1 && it.second == 2 }.mapNotNull { field -> field.third?.let { readFields(it) } }.flatten()
        val points = nested.asSequence()
            .filter { it.second == 2 }
            .mapNotNull { field -> field.third?.let { decodePoint(Base64.encodeToString(it, Base64.NO_WRAP)) } }
            .toList()
        if (points.size >= 2) JSONObject().put("first", pointJson(points[0])).put("second", pointJson(points[1])) else null
    } catch (_: Exception) { null }

    private fun pointJson(point: LtprojInkStrokeDecoder.Point?): Any = point?.let { JSONObject().put("x", it.x).put("y", it.y) } ?: JSONObject.NULL

    /** Minimal protobuf wire reader for the fixed/length-delimited fields used by geometry. */
    private fun readFields(bytes: ByteArray): List<WireField> {
        var pos = 0
        val out = ArrayList<WireField>()
        fun varint(): Long {
            var value = 0L; var shift = 0
            while (shift < 64) {
                require(pos < bytes.size) { "Truncated protobuf varint" }
                val b = bytes[pos++].toInt() and 0xff
                value = value or ((b and 0x7f).toLong() shl shift)
                if (b and 0x80 == 0) return value
                shift += 7
            }
            error("Invalid protobuf varint")
        }
        while (pos < bytes.size) {
            val tag = varint(); val number = (tag ushr 3).toInt(); val wire = (tag and 7).toInt()
            require(number > 0)
            val value = when (wire) {
                0 -> ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(varint()).array()
                1 -> { require(pos + 8 <= bytes.size); bytes.copyOfRange(pos, pos + 8).also { pos += 8 } }
                2 -> { val n = varint().toInt(); require(n >= 0 && pos + n <= bytes.size); bytes.copyOfRange(pos, pos + n).also { pos += n } }
                5 -> { require(pos + 4 <= bytes.size); bytes.copyOfRange(pos, pos + 4).also { pos += 4 } }
                else -> error("Unsupported protobuf wire type $wire")
            }
            out += WireField(number, wire, value)
        }
        return out
    }
    private data class WireField(val first: Int, val second: Int, val third: ByteArray?)
}
