package com.smartnotes.document.pdf

import android.content.Context
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.smartnotes.core.model.TextRange
import com.smartnotes.document.api.DocumentSource
import com.smartnotes.document.api.RenderViewport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PdfDocumentEngineInstrumentationTest {

    private val instrumentation =
        InstrumentationRegistry.getInstrumentation()

    private val context: Context
        get() = instrumentation.targetContext

    private val pdfUri: Uri =
        Uri.parse(
            "content://com.smartnotes.document.pdf.test.provider/27558027250035.pdf"
        )

    @Test
    fun realPdf_documentLifecycleAndExtractionWork() = runBlocking {
        val engine = PdfDocumentEngine(context)

        val handle = engine.open(
            DocumentSource(
                uri = pdfUri.toString(),
                displayName = "27558027250035.pdf"
            )
        )

        try {
            val pageCount = engine.pageCount(handle)

            assertTrue(
                "PDF must contain at least one page",
                pageCount > 0
            )

            val pageText = engine.extractText(handle, 0)

            assertEquals(0, pageText.pageIndex)
            assertFalse(
                "First page must contain extractable text",
                pageText.text.isBlank()
            )

            assertEquals(
                pageText.text.length,
                pageText.characters.size
            )

            assertTrue(
                "Character indices must cover the page text",
                pageText.characters.withIndex().all { (index, character) ->
                    character.characterIndex == index
                }
            )

            val rendered = engine.render(
                document = handle,
                pageIndex = 0,
                viewport = RenderViewport(
                    widthPixels = 1200,
                    heightPixels = 1600,
                    scale = 1.0f
                )
            )

            try {
                assertEquals(0, rendered.pageIndex)
                assertTrue(rendered.widthPixels > 0)
                assertTrue(rendered.heightPixels > 0)
                assertEquals(
                    rendered.widthPixels,
                    rendered.bitmap.width
                )
                assertEquals(
                    rendered.heightPixels,
                    rendered.bitmap.height
                )
                assertFalse(rendered.bitmap.isRecycled)
            } finally {
                rendered.bitmap.recycle()
            }

            val firstCharacter = pageText.characters.first()

            val range = TextRange(
                startCharacter = firstCharacter.characterIndex,
                endCharacter = firstCharacter.characterIndex + 1
            )

            val geometry = engine.geometry(
                document = handle,
                pageIndex = 0,
                range = range
            )

            assertFalse(
                "First extracted character must have geometry",
                geometry.isEmpty()
            )

            geometry.forEach { rect ->
                assertTrue(rect.left <= rect.right)
                assertTrue(rect.top <= rect.bottom)
                assertTrue(rect.width > 0.0)
                assertTrue(rect.height > 0.0)
            }

            val query = pageText.text
                .lineSequence()
                .map { it.trim() }
                .firstOrNull { it.length >= 3 }
                ?: pageText.text.take(3)

            if (query.isNotBlank()) {
                val results = engine.search(handle, query)

                assertFalse(
                    "Search should find text extracted from the same PDF",
                    results.isEmpty()
                )

                val firstResult = results.first()

                assertEquals(
                    query.length,
                    firstResult.range.length
                )

                assertNotNull(firstResult.text)
                assertFalse(firstResult.rectangles.isEmpty())
            }
        } finally {
            engine.close(handle)
        }
    }

    @Test
    fun closedDocumentCannotBeUsed() = runBlocking {
        val engine = PdfDocumentEngine(context)

        val handle = engine.open(
            DocumentSource(
                uri = pdfUri.toString(),
                displayName = "27558027250035.pdf"
            )
        )

        engine.close(handle)

        var failed = false

        try {
            engine.pageCount(handle)
        } catch (error: IllegalStateException) {
            failed = true
        }

        assertTrue(
            "Using a closed document handle must fail",
            failed
        )
    }

@Test
fun geometryDiagnostics() = runBlocking {
    val engine = PdfDocumentEngine(context)

    val handle = engine.open(
        DocumentSource(
            uri = pdfUri.toString(),
            displayName = "27558027250035.pdf"
        )
    )

    try {
        val pageText = engine.extractText(handle, 0)

        val rendered = engine.render(
            document = handle,
            pageIndex = 0,
            viewport = RenderViewport(
                widthPixels = 1200,
                heightPixels = 1600,
                scale = 1.0f
            )
        )

        try {
            val first = pageText.characters.first()

            android.util.Log.i(
                "DocumentWorkspaceGeometry",
                "BITMAP width=${rendered.bitmap.width} height=${rendered.bitmap.height}"
            )

            android.util.Log.i(
                "DocumentWorkspaceGeometry",
                "FIRST rect left=${first.rect.left} top=${first.rect.top} " +
                    "right=${first.rect.right} bottom=${first.rect.bottom} " +
                    "width=${first.rect.width} height=${first.rect.height}"
            )

            android.util.Log.i(
                "DocumentWorkspaceGeometry",
                "FIRST characterIndex=${first.characterIndex} " +
                    "codePoint=${first.codePoint} " +
                    "text=${pageText.text.take(80)}"
            )

            assertTrue(
                "Diagnostic geometry must exist",
                pageText.characters.isNotEmpty()
            )
        } finally {
            rendered.bitmap.recycle()
        }
    } finally {
        engine.close(handle)
    }
}

}
