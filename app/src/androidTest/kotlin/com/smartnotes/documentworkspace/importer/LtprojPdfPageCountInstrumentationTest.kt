package com.smartnotes.documentworkspace.importer

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.smartnotes.document.pdf.PdfDocumentEngine
import com.smartnotes.document.api.DocumentSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class LtprojPdfPageCountInstrumentationTest {

    companion object {
        private const val TAG = "LtprojPdfPageCount"
        private const val IMPORT_DIRECTORY = "imported_ltproj"
        private const val WRITTEN_STATEMENT = "written statement"
        private const val SAY_OF_DEFENDANTS = "say of defendant nos. 2"
    }

    @Test
    fun reportImportedPdfPageCountsAndCheckLiquidTextPageIndex91() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val importRoot = File(context.filesDir, IMPORT_DIRECTORY)

        assertTrue(
            "No imported LiquidText directory exists at ${importRoot.absolutePath}. " +
                "Import the .ltproj project in DocumentWorkspace before running this test.",
            importRoot.isDirectory
        )

        val pdfs = importRoot.walkTopDown()
            .filter { it.isFile && it.extension.equals("pdf", ignoreCase = true) }
            .toList()

        fun normalizedName(file: File): String =
            file.nameWithoutExtension.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()

        // Select a single extracted-documents directory containing both PDFs,
        // so the test cannot accidentally compare files from different imports.
        val candidateDirectories = pdfs.mapNotNull { it.parentFile }.distinct()
        val matchingDirectory = candidateDirectories
            .filter { directory ->
                val names = directory.listFiles()
                    ?.filter { it.isFile && it.extension.equals("pdf", ignoreCase = true) }
                    ?.map { normalizedName(it) }
                    .orEmpty()

                names.any { it.contains(WRITTEN_STATEMENT) } &&
                    names.any { it.contains(SAY_OF_DEFENDANTS) }
            }
            .maxByOrNull { directory ->
                directory.listFiles()
                    ?.filter { it.isFile && it.extension.equals("pdf", ignoreCase = true) }
                    ?.maxOfOrNull { it.lastModified() } ?: 0L
            }

        assertTrue(
            "Could not find Written Statement.pdf and Say of Defendant Nos. 2 &3.pdf " +
                "together in an imported project's extracted documents. " +
                "PDFs found: ${pdfs.joinToString { it.absolutePath }}",
            matchingDirectory != null
        )

        val directory = matchingDirectory!!
        val directoryPdfs = directory.listFiles()
            ?.filter { it.isFile && it.extension.equals("pdf", ignoreCase = true) }
            .orEmpty()

        val writtenStatement = directoryPdfs.firstOrNull {
            normalizedName(it).contains(WRITTEN_STATEMENT)
        } ?: throw IOException("Written Statement.pdf not found in ${directory.absolutePath}")

        val defendantSay = directoryPdfs.firstOrNull {
            normalizedName(it).contains(SAY_OF_DEFENDANTS)
        } ?: throw IOException("Say of Defendant Nos. 2 &3.pdf not found in ${directory.absolutePath}")

        val engine = PdfDocumentEngine(context)

        suspend fun readPageCount(file: File): Int {
            val source = DocumentSource(
                uri = Uri.fromFile(file).toString(),
                displayName = file.name
            )
            val handle = engine.open(source)
            return try {
                engine.pageCount(handle)
            } finally {
                engine.close(handle)
            }
        }

        val writtenStatementPages = readPageCount(writtenStatement)
        val defendantSayPages = readPageCount(defendantSay)

        assertTrue(
            "Written Statement.pdf returned an invalid page count: $writtenStatementPages",
            writtenStatementPages > 0
        )
        assertTrue(
            "Say of Defendant Nos. 2 &3.pdf returned an invalid page count: $defendantSayPages",
            defendantSayPages > 0
        )

        // DocumentWorkspace uses zero-based PDF page indices: valid indices are
        // 0 until pageCount. Therefore index 91 is in range only if pageCount > 91.
        val index91InRange = 91 in 0 until writtenStatementPages

        val report = buildString {
            appendLine("Imported LiquidText PDF diagnostic")
            appendLine("Project documents directory: ${directory.absolutePath}")
            appendLine("Written Statement.pdf: ${writtenStatement.absolutePath}")
            appendLine("Written Statement.pdf page count: $writtenStatementPages")
            appendLine("LiquidText OptionalPageIndex: 91")
            appendLine("Page index 91 valid under zero-based indexing: $index91InRange")
            appendLine("Say of Defendant Nos. 2 &3.pdf: ${defendantSay.absolutePath}")
            appendLine("Say of Defendant Nos. 2 &3.pdf page count: $defendantSayPages")
            appendLine("Note: this confirms index range only, not LiquidText's page-numbering convention.")
        }

        Log.i(TAG, report)
        println(report)
    }
}
