package com.smartnotes.documentworkspace.importer

import android.util.Base64
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decoder for the protobuf-wire-compatible ink payloads observed in LiquidText v2
 * .ltproj archives. This decoder deliberately preserves unknown fields and does not
 * assign semantics to fields 7, 8, 9, 10, or 12 beyond their wire representation.
 *
 * Observed schema:
 * - Blob root: repeated field 1, length-delimited InkStroke messages.
 * - InkStroke field 1: length-delimited color message; color field 1 is a packed
 *   source colour. For the supplied archive its channel order is ABGR (the preview
 *   confirms 0xFF0000FF is red), and it is converted explicitly to Android ARGB.
 * - InkStroke field 2: rectangle message containing point messages in fields 1 and 2.
 * - Point fields 1 and 2: fixed64 little-endian doubles x and y.
 * - InkStroke field 4: raw little-endian double pairs (x, y), 16 bytes per point.
 * - Other fields are retained as opaque metadata; their meanings are not yet established.
 *
 * This is a format decoder, not a complete .ltproj importer. Coordinates are returned in
 * the original LiquidText coordinate space and must not be assumed to be PDF points without
 * resolving the associated InkSurface and its attached document/page.
 */
object LtprojInkStrokeDecoder {
    data class Point(val x: Double, val y: Double)

    data class Rect(val first: Point?, val second: Point?)

    data class SourceColor(
        val packedValue: Int,
        val alpha: Int,
        val red: Int,
        val green: Int,
        val blue: Int
    ) {
        fun toCssRgba(): String = "#%02X%02X%02X%02X".format(red, green, blue, alpha)

        fun toAndroidColorInt(): Int =
            (alpha shl 24) or (red shl 16) or (green shl 8) or blue
    }

    data class OpaqueField(
        val number: Int,
        val wireType: Int,
        val varintValue: Long? = null,
        val bytes: ByteArray? = null
    )

    data class InkStroke(
        val index: Int,
        val color: SourceColor?,
        val bounds: Rect?,
        val points: List<Point>,
        val opaqueFields: List<OpaqueField>,
        val rawMessage: ByteArray
    )

    /** Decode a blob extracted from Blobs/fobjz<InkSubArchive.ObjUID>z... */
    fun decodeBlob(blob: ByteArray): List<InkStroke> {
        val root = ProtoReader(blob).readAll()
        val result = ArrayList<InkStroke>()
        root.forEach { field ->
            if (field.number == 1 && field.wireType == 2) {
                result += decodeStroke(field.bytes!!, result.size)
            }
        }
        require(result.isNotEmpty()) {
            "No InkStroke records (root field 1) were found in the supplied blob."
        }
        return result
    }

    /** Decode InkStrokeList, which is stored as Base64 directly on InkLink entities. */
    fun decodeBase64InkStrokeList(value: String): List<InkStroke> {
        val bytes = try {
            Base64.decode(value, Base64.DEFAULT)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("InkStrokeList is not valid Base64.", e)
        }
        return decodeBlob(bytes)
    }

    private fun decodeStroke(raw: ByteArray, index: Int): InkStroke {
        val fields = ProtoReader(raw).readAll()
        var color: SourceColor? = null
        var bounds: Rect? = null
        var points: List<Point> = emptyList()
        val opaque = ArrayList<OpaqueField>()

        fields.forEach { field ->
            when {
                field.number == 1 && field.wireType == 2 -> color = decodeColor(field.bytes!!)
                field.number == 2 && field.wireType == 2 -> bounds = decodeRect(field.bytes!!)
                field.number == 4 && field.wireType == 2 -> points = decodePointArray(field.bytes!!)
                else -> opaque += OpaqueField(
                    number = field.number,
                    wireType = field.wireType,
                    varintValue = field.varintValue,
                    bytes = field.bytes?.copyOf()
                )
            }
        }
        return InkStroke(index, color, bounds, points, opaque, raw.copyOf())
    }

    private fun decodeColor(raw: ByteArray): SourceColor? {
        val field = ProtoReader(raw).readAll().firstOrNull { it.number == 1 && it.wireType == 5 }
            ?: return null
        val argb = ByteBuffer.wrap(field.bytes!!).order(ByteOrder.LITTLE_ENDIAN).int
        return SourceColor(
            packedValue = argb,
            alpha = (argb ushr 24) and 0xFF,
            red = argb and 0xFF,
            green = (argb ushr 8) and 0xFF,
            blue = (argb ushr 16) and 0xFF
        )
    }

    private fun decodePoint(raw: ByteArray): Point? {
        var x: Double? = null
        var y: Double? = null
        ProtoReader(raw).readAll().forEach { field ->
            if (field.wireType == 1 && field.number == 1) {
                x = ByteBuffer.wrap(field.bytes!!).order(ByteOrder.LITTLE_ENDIAN).double
            } else if (field.wireType == 1 && field.number == 2) {
                y = ByteBuffer.wrap(field.bytes!!).order(ByteOrder.LITTLE_ENDIAN).double
            }
        }
        if (x == null || y == null) return null
        require(x!!.isFinite() && y!!.isFinite()) { "Ink point contains a non-finite coordinate." }
        return Point(x!!, y!!)
    }

    private fun decodeRect(raw: ByteArray): Rect? {
        var first: Point? = null
        var second: Point? = null
        ProtoReader(raw).readAll().forEach { field ->
            if (field.wireType == 2 && field.number == 1) first = decodePoint(field.bytes!!)
            if (field.wireType == 2 && field.number == 2) second = decodePoint(field.bytes!!)
        }
        return if (first == null && second == null) null else Rect(first, second)
    }

    private fun decodePointArray(raw: ByteArray): List<Point> {
        require(raw.size % 16 == 0) {
            "Ink point payload must contain little-endian (x, y) double pairs; got ${raw.size} bytes."
        }
        val buffer = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val points = ArrayList<Point>(raw.size / 16)
        while (buffer.remaining() >= 16) {
            val x = buffer.double
            val y = buffer.double
            require(x.isFinite() && y.isFinite()) { "Ink point array contains a non-finite coordinate." }
            points += Point(x, y)
        }
        return points
    }

    private data class WireField(
        val number: Int,
        val wireType: Int,
        val varintValue: Long? = null,
        val bytes: ByteArray? = null
    )

    private class ProtoReader(private val source: ByteArray) {
        private var position = 0

        fun readAll(): List<WireField> {
            val result = ArrayList<WireField>()
            while (position < source.size) {
                val tag = readVarint()
                val numberLong = tag ushr 3
                val wireType = (tag and 7L).toInt()
                require(numberLong in 1L..536_870_911L) {
                    "Invalid protobuf field number $numberLong at byte $position."
                }
                val number = numberLong.toInt()
                when (wireType) {
                    0 -> result += WireField(number, wireType, varintValue = readVarint())
                    1 -> result += WireField(number, wireType, bytes = readBytes(8))
                    2 -> {
                        val length = readVarint()
                        require(length >= 0L && length <= Int.MAX_VALUE.toLong()) {
                            "Invalid protobuf field length $length."
                        }
                        result += WireField(number, wireType, bytes = readBytes(length.toInt()))
                    }
                    5 -> result += WireField(number, wireType, bytes = readBytes(4))
                    else -> throw IllegalArgumentException("Unsupported protobuf wire type $wireType at byte $position.")
                }
            }
            return result
        }

        private fun readBytes(length: Int): ByteArray {
            require(length >= 0 && position <= source.size - length) {
                "Truncated protobuf field: requested $length bytes at offset $position of ${source.size}."
            }
            return source.copyOfRange(position, position + length).also { position += length }
        }

        private fun readVarint(): Long {
            var result = 0L
            var shift = 0
            while (shift < 64) {
                require(position < source.size) { "Truncated protobuf varint at byte $position." }
                val byte = source[position++].toInt() and 0xFF
                if (shift == 63 && (byte and 0x7E) != 0) {
                    throw IllegalArgumentException("Protobuf varint overflows 64 bits at byte $position.")
                }
                result = result or ((byte and 0x7F).toLong() shl shift)
                if ((byte and 0x80) == 0) return result
                shift += 7
            }
            throw IllegalArgumentException("Invalid protobuf varint at byte $position.")
        }
    }
}
