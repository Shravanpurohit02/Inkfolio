package com.smartnotes.document.pdf.ocr

import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import com.google.android.gms.tasks.OnCompleteListener
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.smartnotes.core.model.CharacterGeometry
import com.smartnotes.core.model.PageText
import com.smartnotes.core.model.TextRect
import java.util.concurrent.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

class MlKitOcrEngine : OcrEngine {

    private companion object {
        const val TAG = "MlKitOcrEngine"

        const val MAX_RENDER_DIMENSION = 2400
        const val MAX_RENDER_SCALE = 2.5f

        const val SAME_SYMBOL_OVERLAP = 0.65
        const val SAME_LINE_VERTICAL_FACTOR = 0.50
        const val SPACE_WIDTH_FACTOR = 0.20

        /*
         * Lower number wins when two recognizers report the same glyph
         * with effectively identical confidence.
         *
         * Japanese is preferred over Chinese for shared Han characters
         * because Japanese recognition also handles Kana.
         */
        const val PRIORITY_LATIN = 0
        const val PRIORITY_DEVANAGARI = 1
    }

    private data class RecognizerSpec(
        val name: String,
        val priority: Int,
        val recognizer: TextRecognizer
    )

    private data class Candidate(
        val codePoint: Int,
        val rect: TextRect,
        val confidence: Float,
        val priority: Int
    )

    private val recognizers = listOf(
        RecognizerSpec(
            name = "Latin",
            priority = PRIORITY_LATIN,
            recognizer = TextRecognition.getClient(
                TextRecognizerOptions.DEFAULT_OPTIONS
            )
        ),
        RecognizerSpec(
            name = "Devanagari",
            priority = PRIORITY_DEVANAGARI,
            recognizer = TextRecognition.getClient(
                DevanagariTextRecognizerOptions.Builder().build()
            )
        ),
    )

    override suspend fun recognize(
        bitmap: Bitmap,
        pageIndex: Int,
        coordinateScaleX: Double,
        coordinateScaleY: Double
    ): PageText {
        require(pageIndex >= 0)
        require(!bitmap.isRecycled)
        require(coordinateScaleX > 0.0)
        require(coordinateScaleY > 0.0)

        val image = InputImage.fromBitmap(bitmap, 0)
        val candidates = ArrayList<Candidate>()

        for (spec in recognizers) {
            try {
                val result = spec.recognizer.process(image).awaitTask()

                collectSymbols(
                    result = result,
                    priority = spec.priority,
                    coordinateScaleX = coordinateScaleX,
                    coordinateScaleY = coordinateScaleY,
                    output = candidates
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                Log.w(
                    TAG,
                    "OCR recognizer ${spec.name} failed on page $pageIndex",
                    error
                )
            }
        }

        if (candidates.isEmpty()) {
            return PageText(
                pageIndex = pageIndex,
                text = "",
                characters = emptyList()
            )
        }

        val deduplicated = deduplicate(candidates)

        return buildPageText(
            pageIndex = pageIndex,
            characters = deduplicated
        )
    }

    private fun collectSymbols(
        result: Text,
        priority: Int,
        coordinateScaleX: Double,
        coordinateScaleY: Double,
        output: MutableList<Candidate>
    ) {
        for (block in result.textBlocks) {
            for (line in block.lines) {
                for (element in line.elements) {
                    for (symbol in element.symbols) {
                        val rawText = symbol.text
                        val boundingBox = symbol.boundingBox

                        if (rawText.isEmpty() || boundingBox == null) {
                            continue
                        }

                        val rect = toPageRect(
                            boundingBox = boundingBox,
                            coordinateScaleX = coordinateScaleX,
                            coordinateScaleY = coordinateScaleY
                        )

                        if (rect.width <= 0.0 || rect.height <= 0.0) {
                            continue
                        }

                        val codePoints = rawText.codePoints().toArray()

                        if (codePoints.isEmpty()) {
                            continue
                        }

                        val confidence =
                            symbol.confidence.coerceIn(0.0f, 1.0f)

                        /*
                         * A symbol normally represents one Unicode character.
                         * If the recognizer returns a multi-code-point symbol,
                         * divide its horizontal box proportionally by UTF-16
                         * code-unit length, matching the existing PDF extractor.
                         */
                        var utf16Offset = 0

                        for (codePoint in codePoints) {
                            val length = Character.charCount(codePoint)

                            val startRatio =
                                utf16Offset.toDouble() /
                                    rawText.length.toDouble()

                            val endRatio =
                                (utf16Offset + length).toDouble() /
                                    rawText.length.toDouble()

                            if (isExpectedForRecognizer(codePoint, priority)) {
                                output += Candidate(
                                    codePoint = codePoint,
                                    rect = TextRect(
                                        left =
                                            rect.left +
                                                rect.width * startRatio,
                                        top = rect.top,
                                        right =
                                            rect.left +
                                                rect.width * endRatio,
                                        bottom = rect.bottom
                                    ),
                                    confidence = confidence,
                                    priority = priority
                                )
                            }

                            utf16Offset += length
                        }
                    }
                }
            }
        }
    }

    /**
     * Each ML Kit recognizer is specialized for a script. Keeping characters
     * outside that script lets a weak cross-script guess compete with the
     * recognizer designed for it and can add false positives to mixed pages.
     * Common digits and punctuation remain eligible across recognizers.
     */
    private fun isExpectedForRecognizer(
        codePoint: Int,
        priority: Int
    ): Boolean {
        val type = Character.getType(codePoint)
        if (
            Character.isDigit(codePoint) ||
            type == Character.CONNECTOR_PUNCTUATION.toInt() ||
            type == Character.DASH_PUNCTUATION.toInt() ||
            type == Character.START_PUNCTUATION.toInt() ||
            type == Character.END_PUNCTUATION.toInt() ||
            type == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.OTHER_PUNCTUATION.toInt() ||
            type == Character.MATH_SYMBOL.toInt() ||
            type == Character.CURRENCY_SYMBOL.toInt() ||
            type == Character.MODIFIER_SYMBOL.toInt() ||
            type == Character.OTHER_SYMBOL.toInt()
        ) {
            return true
        }

        val script = Character.UnicodeScript.of(codePoint)
        return when (priority) {
            PRIORITY_LATIN -> script == Character.UnicodeScript.LATIN
            PRIORITY_DEVANAGARI -> script == Character.UnicodeScript.DEVANAGARI
            else -> false
        }
    }

    private fun toPageRect(
        boundingBox: Rect,
        coordinateScaleX: Double,
        coordinateScaleY: Double
    ): TextRect {
        return TextRect(
            left = boundingBox.left.toDouble() / coordinateScaleX,
            top = boundingBox.top.toDouble() / coordinateScaleY,
            right = boundingBox.right.toDouble() / coordinateScaleX,
            bottom = boundingBox.bottom.toDouble() / coordinateScaleY
        )
    }

    private fun deduplicate(
        candidates: List<Candidate>
    ): List<Candidate> {
        val ordered = candidates.sortedWith(
            compareByDescending<Candidate> {
                it.confidence
            }.thenBy {
                it.priority
            }
        )

        val accepted = ArrayList<Candidate>()

        for (candidate in ordered) {
            val duplicateIndex =
                accepted.indexOfFirst { existing ->
                    sameSymbol(existing, candidate)
                }

            if (duplicateIndex < 0) {
                accepted += candidate
            }
        }

        return accepted.sortedWith(
            compareBy<Candidate> {
                it.rect.top
            }.thenBy {
                it.rect.left
            }
        )
    }

    private fun sameSymbol(
        first: Candidate,
        second: Candidate
    ): Boolean {
        val overlap =
            intersectionArea(first.rect, second.rect)

        if (overlap <= 0.0) {
            return false
        }

        val firstArea =
            maxOf(first.rect.width * first.rect.height, 0.000001)

        val secondArea =
            maxOf(second.rect.width * second.rect.height, 0.000001)

        val smallerArea =
            minOf(firstArea, secondArea)

        return overlap / smallerArea >= SAME_SYMBOL_OVERLAP
    }

    private fun intersectionArea(
        first: TextRect,
        second: TextRect
    ): Double {
        val left = maxOf(first.left, second.left)
        val top = maxOf(first.top, second.top)
        val right = minOf(first.right, second.right)
        val bottom = minOf(first.bottom, second.bottom)

        if (right <= left || bottom <= top) {
            return 0.0
        }

        return (right - left) * (bottom - top)
    }

    private data class OcrLineGroup(
        val characters: MutableList<Candidate>,
        var top: Double,
        var bottom: Double
    ) {
        val centerY: Double
            get() = (top + bottom) / 2.0
    }

    /**
     * The multi-recognizer merge discards ML Kit's original line boundaries.
     * Reconstruct lines from vertical overlap before sorting glyphs horizontally.
     * Sorting individual glyphs by top/left can scramble text when glyph heights
     * vary, especially punctuation, superscripts, and mixed scripts.
     */
    private fun groupIntoLines(
        characters: List<Candidate>
    ): List<List<Candidate>> {
        val lines = ArrayList<OcrLineGroup>()

        for (character in characters.sortedWith(
            compareBy<Candidate> { (it.rect.top + it.rect.bottom) / 2.0 }
                .thenBy { it.rect.left }
        )) {
            val rect = character.rect
            val centerY = (rect.top + rect.bottom) / 2.0
            val height = maxOf(rect.height, 1.0)
            var bestLine: OcrLineGroup? = null
            var bestDistance = Double.MAX_VALUE

            for (line in lines) {
                val lineHeight = maxOf(line.bottom - line.top, 1.0)
                val verticalOverlap = maxOf(
                    0.0,
                    minOf(rect.bottom, line.bottom) - maxOf(rect.top, line.top)
                )
                val overlapRatio = verticalOverlap / minOf(height, lineHeight)
                val centerDistance = kotlin.math.abs(centerY - line.centerY)
                val centerTolerance = maxOf(height, lineHeight) * 0.42

                if (overlapRatio >= 0.28 || centerDistance <= centerTolerance) {
                    if (centerDistance < bestDistance) {
                        bestDistance = centerDistance
                        bestLine = line
                    }
                }
            }

            if (bestLine == null) {
                lines += OcrLineGroup(
                    characters = arrayListOf(character),
                    top = rect.top,
                    bottom = rect.bottom
                )
            } else {
                bestLine.characters += character
                bestLine.top = minOf(bestLine.top, rect.top)
                bestLine.bottom = maxOf(bestLine.bottom, rect.bottom)
            }
        }

        return lines
            .sortedWith(
                compareBy<OcrLineGroup> { it.top }
                    .thenBy { line -> line.characters.minOf { it.rect.left } }
            )
            .map { line -> line.characters.sortedBy { it.rect.left } }
    }

    private fun buildPageText(
        pageIndex: Int,
        characters: List<Candidate>
    ): PageText {
        val lines = groupIntoLines(characters)
        val text = StringBuilder()
        val geometry = ArrayList<CharacterGeometry>()
        var previousLineLast: Candidate? = null

        for (line in lines) {
            if (line.isEmpty()) continue

            val previous = previousLineLast
            if (previous != null) {
                val newlineIndex = text.length
                text.append('\n')
                geometry += CharacterGeometry(
                    characterIndex = newlineIndex,
                    codePoint = '\n'.code,
                    rect = TextRect(
                        left = previous.rect.left,
                        top = previous.rect.bottom,
                        right = previous.rect.left,
                        bottom = previous.rect.bottom
                    )
                )
            }

            var previousCharacter: Candidate? = null
            for (current in line) {
                val prior = previousCharacter
                if (prior != null && shouldInsertSpace(prior, current)) {
                    val spaceIndex = text.length
                    text.append(' ')
                    geometry += CharacterGeometry(
                        characterIndex = spaceIndex,
                        codePoint = ' '.code,
                        rect = TextRect(
                            left = prior.rect.right,
                            top = prior.rect.top,
                            right = maxOf(prior.rect.right, current.rect.left),
                            bottom = prior.rect.bottom
                        )
                    )
                }

                appendGeometry(
                    text = text,
                    geometry = geometry,
                    codePoint = current.codePoint,
                    rect = current.rect
                )
                previousCharacter = current
            }
            previousLineLast = line.last()
        }

        check(geometry.size == text.length) {
            "OCR character geometry mismatch: " +
                "characters=${geometry.size}, " +
                "textLength=${text.length}"
        }

        return PageText(
            pageIndex = pageIndex,
            text = text.toString(),
            characters = geometry
        )
    }

    private fun shouldInsertSpace(
        previous: Candidate,
        current: Candidate
    ): Boolean {
        if (isCjkLike(previous.codePoint) &&
            isCjkLike(current.codePoint)
        ) {
            return false
        }

        val horizontalGap =
            current.rect.left -
                previous.rect.right

        if (horizontalGap <= 0.0) {
            return false
        }

        val estimatedSpace =
            maxOf(
                previous.rect.height * SPACE_WIDTH_FACTOR,
                1.0
            )

        return horizontalGap > estimatedSpace
    }

    private fun isCjkLike(codePoint: Int): Boolean {
        return codePoint in 0x3040..0x309F ||   // Hiragana
            codePoint in 0x30A0..0x30FF ||       // Katakana
            codePoint in 0x3400..0x4DBF ||       // CJK Extension A
            codePoint in 0x4E00..0x9FFF ||       // CJK Unified
            codePoint in 0xAC00..0xD7AF          // Hangul
    }

    private fun appendGeometry(
        text: StringBuilder,
        geometry: MutableList<CharacterGeometry>,
        codePoint: Int,
        rect: TextRect
    ) {
        val characterIndex = text.length

        text.appendCodePoint(codePoint)

        val codePointLength =
            Character.charCount(codePoint)

        geometry += CharacterGeometry(
            characterIndex = characterIndex,
            codePoint = codePoint,
            rect = rect
        )

        for (continuation in 1 until codePointLength) {
            geometry += CharacterGeometry(
                characterIndex = characterIndex + continuation,
                codePoint = codePoint,
                rect = rect
            )
        }
    }

    override fun close() {
        recognizers.forEach { spec ->
            runCatching {
                spec.recognizer.close()
            }.onFailure { error ->
                Log.w(
                    TAG,
                    "Unable to close OCR recognizer ${spec.name}",
                    error
                )
            }
        }
    }

    private suspend fun <T> Task<T>.awaitTask(): T =
        suspendCancellableCoroutine { continuation ->
            addOnCompleteListener(
                OnCompleteListener { task ->
                    if (task.isCanceled) {
                        continuation.resumeWithException(
                            CancellationException(
                                "ML Kit OCR task was cancelled"
                            )
                        )
                    } else {
                        val exception = task.exception

                        if (exception != null) {
                            continuation.resumeWithException(
                                exception
                            )
                        } else {
                            val result = task.result

                            if (result == null) {
                                continuation.resumeWithException(
                                    IllegalStateException(
                                        "ML Kit OCR returned a null result"
                                    )
                                )
                            } else {
                                continuation.resume(result)
                            }
                        }
                    }
                }
            )
        }
}
