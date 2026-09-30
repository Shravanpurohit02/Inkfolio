package com.smartnotes.document.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import com.smartnotes.core.model.CharacterGeometry
import com.smartnotes.core.model.PageText
import com.smartnotes.core.model.TextRange
import com.smartnotes.core.model.TextRect
import com.smartnotes.document.api.DocumentEngine
import com.smartnotes.document.api.DocumentHandle
import com.smartnotes.document.api.DocumentSearchHit
import com.smartnotes.document.api.DocumentSource
import com.smartnotes.document.api.PageSize
import com.smartnotes.document.api.RenderViewport
import com.smartnotes.document.api.RenderedPage
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.font.PDType3Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.Closeable
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class PdfDocumentEngine(
    context: Context
) : DocumentEngine {

    private val appContext = context.applicationContext
    private val documents = ConcurrentHashMap<String, OpenPdfDocument>()

    init {
        PDFBoxResourceLoader.init(appContext)
    }

    override suspend fun open(source: DocumentSource): DocumentHandle {
        val uri = Uri.parse(source.uri)

        val descriptor = appContext.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IOException("Unable to open PDF: ${source.uri}")

        return try {
            val renderer = PdfRenderer(descriptor)

            try {
                val inputStream = appContext.contentResolver.openInputStream(uri)
                    ?: throw IOException("Unable to read PDF: ${source.uri}")

                val pdfDocument = try {
                    PDDocument.load(inputStream)
                } finally {
                    inputStream.close()
                }

                val handle = DocumentHandle(UUID.randomUUID().toString())

                documents[handle.id] = OpenPdfDocument(
                    source = source,
                    renderer = renderer,
                    pdfDocument = pdfDocument
                )

                handle
            } catch (error: Throwable) {
                renderer.close()
                throw error
            }
        } catch (error: Throwable) {
            descriptor.close()
            throw error
        }
    }

    override suspend fun close(document: DocumentHandle) {
        documents.remove(document.id)?.close()
    }

    override suspend fun pageCount(document: DocumentHandle): Int {
        return requireDocument(document).useLocked {
            renderer.pageCount
        }
    }

    override suspend fun pageSizes(
        document: DocumentHandle
    ): List<PageSize> {
        return requireDocument(document).useLocked {
            val count = renderer.pageCount
            ArrayList<PageSize>(count).apply {
                for (pageIndex in 0 until count) {
                    renderer.openPage(pageIndex).use { page ->
                        add(
                            PageSize(
                                pageIndex = pageIndex,
                                widthPixels = page.width,
                                heightPixels = page.height
                            )
                        )
                    }
                }
            }
        }
    }

    override suspend fun render(
        document: DocumentHandle,
        pageIndex: Int,
        viewport: RenderViewport
    ): RenderedPage {
        return requireDocument(document).useLocked {
            checkPageIndex(pageIndex, renderer.pageCount)

            renderer.openPage(pageIndex).use { page ->
                val scale = viewport.scale

                val width = max(1, (page.width * scale).toInt())
                val height = max(1, (page.height * scale).toInt())

                val bitmap = Bitmap.createBitmap(
                    width,
                    height,
                    Bitmap.Config.ARGB_8888
                )

                try {
                    val matrix = Matrix().apply {
                        setScale(scale, scale)
                        postTranslate(
                            -viewport.offsetX * scale,
                            -viewport.offsetY * scale
                        )
                    }

                    page.render(
                        bitmap,
                        null,
                        matrix,
                        PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY
                    )

                    RenderedPage(
                        pageIndex = pageIndex,
                        bitmap = bitmap,
                        widthPixels = width,
                        heightPixels = height,
                        scale = scale
                    )
                } catch (error: Throwable) {
                    bitmap.recycle()
                    throw error
                }
            }
        }
    }

    override suspend fun extractText(
        document: DocumentHandle,
        pageIndex: Int
    ): PageText {
        return requireDocument(document).useLocked {
            checkPageIndex(pageIndex, pdfDocument.numberOfPages)

            PositionedTextExtractor().extract(
                pdfDocument,
                pageIndex
            )
        }
    }

    override suspend fun search(
        document: DocumentHandle,
        query: String
    ): List<DocumentSearchHit> {
        val normalizedQuery = query.trim()

        if (normalizedQuery.isEmpty()) {
            return emptyList()
        }

        return requireDocument(document).useLocked {
            val results = ArrayList<DocumentSearchHit>()

            for (pageIndex in 0 until pdfDocument.numberOfPages) {
                val pageText = PositionedTextExtractor().extract(
                    pdfDocument,
                    pageIndex
                )

                val sourceText = pageText.text
                var searchStart = 0

                while (searchStart < sourceText.length) {
                    val found = sourceText.indexOf(
                        normalizedQuery,
                        searchStart,
                        ignoreCase = true
                    )

                    if (found < 0) {
                        break
                    }

                    val end = found + normalizedQuery.length

                    val range = TextRange(
                        startCharacter = found,
                        endCharacter = end
                    )

                    val rectangles = pageText.characters
                        .filter { it.characterIndex in found until end }
                        .map { it.rect }
                        .mergeAdjacentRects()

                    if (rectangles.isNotEmpty()) {
                        results += DocumentSearchHit(
                            pageIndex = pageIndex,
                            range = range,
                            text = sourceText.substring(found, end),
                            rectangles = rectangles
                        )
                    }

                    searchStart = max(end, found + 1)
                }
            }

            results
        }
    }

    override suspend fun geometry(
        document: DocumentHandle,
        pageIndex: Int,
        range: TextRange
    ): List<TextRect> {
        return requireDocument(document).useLocked {
            checkPageIndex(pageIndex, pdfDocument.numberOfPages)

            val pageText = PositionedTextExtractor().extract(
                pdfDocument,
                pageIndex
            )

            require(range.endCharacter <= pageText.text.length) {
                "Text range exceeds page text length"
            }

            pageText.characters
                .filter {
                    it.characterIndex in range.startCharacter until range.endCharacter
                }
                .map { it.rect }
                .mergeAdjacentRects()
        }
    }

    private fun requireDocument(
        handle: DocumentHandle
    ): OpenPdfDocument {
        return documents[handle.id]
            ?: throw IllegalStateException(
                "PDF document is not open: ${handle.id}"
            )
    }

    private fun checkPageIndex(
        pageIndex: Int,
        pageCount: Int
    ) {
        require(pageIndex in 0 until pageCount) {
            "Invalid page index $pageIndex. Page count: $pageCount"
        }
    }

    private class OpenPdfDocument(
        val source: DocumentSource,
        val renderer: PdfRenderer,
        val pdfDocument: PDDocument
    ) : Closeable {

        private val lock = Any()
        private var closed = false

        fun <T> useLocked(
            block: OpenPdfDocument.() -> T
        ): T {
            synchronized(lock) {
                check(!closed) {
                    "PDF document is closed: ${source.displayName}"
                }

                return block()
            }
        }

        override fun close() {
            synchronized(lock) {
                if (closed) {
                    return
                }

                closed = true

                try {
                    renderer.close()
                } finally {
                    pdfDocument.close()
                }
            }
        }
    }

    private class PositionedTextExtractor {

        fun extract(
            document: PDDocument,
            pageIndex: Int
        ): PageText {
            val stripper = CharacterCollector()

            stripper.startPage = pageIndex + 1
            stripper.endPage = pageIndex + 1
            stripper.sortByPosition = false
            stripper.getText(document)

            return stripper.result(pageIndex)
        }
    }

    private class CharacterCollector : PDFTextStripper() {

        private val positioned = ArrayList<PositionedCharacter>()

        override fun processTextPosition(text: TextPosition) {
            val unicode = text.unicode ?: return

            if (unicode.isEmpty()) {
                return
            }

            val x = text.xDirAdj
            val y = text.yDirAdj
            val width = max(0f, text.widthDirAdj)

            val verticalBounds = fontVerticalBounds(text)
            val yScale = abs(text.textMatrix.scalingFactorY)

            val rawTop = y - verticalBounds.second * yScale
            val rawBottom = y - verticalBounds.first * yScale

            val top = min(rawTop, rawBottom)
            val bottom = max(rawTop, rawBottom)

            var offset = 0

            unicode.codePoints().forEach { codePoint ->
                val codePointLength = Character.charCount(codePoint)

                val ratioStart =
                    offset.toFloat() / unicode.length.toFloat()

                val ratioEnd =
                    (offset + codePointLength).toFloat() /
                        unicode.length.toFloat()

                val charLeft = x + width * ratioStart
                val charRight = x + width * ratioEnd

                positioned += PositionedCharacter(
                    codePoint = codePoint,
                    rect = TextRect(
                        left = charLeft.toDouble(),
                        top = top.toDouble(),
                        right = charRight.toDouble(),
                        bottom = bottom.toDouble()
                    )
                )

                offset += codePointLength
            }
        }

        private fun fontVerticalBounds(
            text: TextPosition
        ): Pair<Float, Float> {
            val font = text.font
            val boundingBox = font.boundingBox

            val lowerLeftY = boundingBox.lowerLeftY
            val upperRightY = boundingBox.upperRightY

            if (font is PDType3Font) {
                val fontMatrix = font.fontMatrix

                val lower =
                    fontMatrix.transformPoint(
                        0f,
                        lowerLeftY
                    ).y

                val upper =
                    fontMatrix.transformPoint(
                        0f,
                        upperRightY
                    ).y

                return min(lower, upper) to max(lower, upper)
            }

            val scale = 1f / 1000f

            val lower = lowerLeftY * scale
            val upper = upperRightY * scale

            return min(lower, upper) to max(lower, upper)
        }


        fun result(pageIndex: Int): PageText {
            val ordered = positioned.sortedWith(
                compareBy<PositionedCharacter> {
                    it.rect.top
                }.thenBy {
                    it.rect.left
                }
            )

            val text = StringBuilder()
            val characters = ArrayList<CharacterGeometry>()

            var previous: PositionedCharacter? = null

            ordered.forEach { current ->
                val previousCharacter = previous

                if (previousCharacter != null) {
                    val verticalDistance =
                        abs(
                            current.rect.top -
                                previousCharacter.rect.top
                        )

                    val previousHeight =
                        previousCharacter.rect.height

                    val sameLine =
                        verticalDistance <= previousHeight * 0.5

                    if (!sameLine) {
                        val characterIndex = text.length

                        text.append('\n')

                        characters += CharacterGeometry(
                            characterIndex = characterIndex,
                            codePoint = '\n'.code,
                            rect = TextRect(
                                left = previousCharacter.rect.left,
                                top = previousCharacter.rect.bottom,
                                right = previousCharacter.rect.left,
                                bottom = previousCharacter.rect.bottom
                            )
                        )
                    } else {
                        val horizontalGap =
                            current.rect.left -
                                previousCharacter.rect.right

                        val estimatedSpace =
                            max(
                                previousCharacter.rect.height * 0.20,
                                1.0
                            )

                        if (horizontalGap > estimatedSpace) {
                            val characterIndex = text.length

                            text.append(' ')

                            characters += CharacterGeometry(
                                characterIndex = characterIndex,
                                codePoint = ' '.code,
                                rect = TextRect(
                                    left = previousCharacter.rect.right,
                                    top = previousCharacter.rect.top,
                                    right = max(previousCharacter.rect.right, current.rect.left),
                                    bottom = previousCharacter.rect.bottom
                                )
                            )
                        }
                    }
                }

                val characterIndex = text.length

                text.appendCodePoint(current.codePoint)

                val codePointLength =
                    Character.charCount(current.codePoint)

                characters += CharacterGeometry(
                    characterIndex = characterIndex,
                    codePoint = current.codePoint,
                    rect = current.rect
                )

                for (continuation in 1 until codePointLength) {
                    characters += CharacterGeometry(
                        characterIndex = characterIndex + continuation,
                        codePoint = current.codePoint,
                        rect = current.rect
                    )
                }

                previous = current
            }

            check(characters.size == text.length) {
                "Character geometry map mismatch: characters=${characters.size}, textLength=${text.length}"
            }

            return PageText(
                pageIndex = pageIndex,
                text = text.toString(),
                characters = characters
            )
        }
    }
    private data class PositionedCharacter(
        val codePoint: Int,
        val rect: TextRect
    )
}

private fun List<TextRect>.mergeAdjacentRects(): List<TextRect> {
    if (isEmpty()) {
        return emptyList()
    }

    val sorted = sortedWith(
        compareBy<TextRect> { it.top }
            .thenBy { it.left }
    )

    val result = ArrayList<TextRect>()

    sorted.forEach { current ->
        val previous = result.lastOrNull()

        if (previous == null) {
            result += current
            return@forEach
        }

        val sameLine =
            abs(current.top - previous.top) <=
                max(previous.height, current.height) * 0.5

        val touching =
            current.left <= previous.right + 1.5

        if (sameLine && touching) {
            result[result.lastIndex] = TextRect(
                left = minOf(previous.left, current.left),
                top = minOf(previous.top, current.top),
                right = maxOf(previous.right, current.right),
                bottom = maxOf(previous.bottom, current.bottom)
            )
        } else {
            result += current
        }
    }

    return result
}
