package com.smartnotes.documentworkspace

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.smartnotes.core.model.PageText
import com.smartnotes.document.api.DocumentHandle
import com.smartnotes.document.api.DocumentSource
import com.smartnotes.document.api.RenderViewport
import com.smartnotes.document.pdf.PdfDocumentEngine
import com.smartnotes.document.selection.SelectionResult
import com.smartnotes.documentworkspace.reader.DocumentViewport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : Activity() {

    companion object {
        private const val OPEN_DOCUMENT_REQUEST_CODE = 1001
        private const val RENDER_WIDTH_PIXELS = 1600
        private const val RENDER_HEIGHT_PIXELS = 2200
    }

    private val activityScope =
        CoroutineScope(
            SupervisorJob() +
                Dispatchers.Main.immediate
        )

    private lateinit var statusText: TextView
    private lateinit var selectionText: TextView
    private lateinit var openButton: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var documentViewport: DocumentViewport

    private val documentEngine by lazy {
        PdfDocumentEngine(applicationContext)
    }

    private var documentHandle: DocumentHandle? = null

    private val displayedBitmaps =
        ArrayList<Bitmap>()

    private val pageTexts =
        ArrayList<PageText>()

    override fun onCreate(
        savedInstanceState: Bundle?
    ) {
        super.onCreate(
            savedInstanceState
        )

        buildReaderUi()
    }

    private fun buildReaderUi() {
        val root =
            LinearLayout(this).apply {
                orientation =
                    LinearLayout.VERTICAL

                setBackgroundColor(
                    Color.WHITE
                )
            }

        val toolbar =
            LinearLayout(this).apply {
                orientation =
                    LinearLayout.HORIZONTAL

                gravity =
                    Gravity.CENTER_VERTICAL

                setPadding(
                    dp(16),
                    dp(12),
                    dp(16),
                    dp(8)
                )
            }

        val title =
            TextView(this).apply {
                text =
                    "DocumentWorkspace"

                textSize =
                    24f

                setTextColor(
                    Color.BLACK
                )

                layoutParams =
                    LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f
                    )
            }

        openButton =
            Button(this).apply {
                text =
                    "OPEN PDF"

                setOnClickListener {
                    openPdfPicker()
                }
            }

        toolbar.addView(
            title
        )

        toolbar.addView(
            openButton
        )

        statusText =
            TextView(this).apply {
                text =
                    "No PDF opened"

                textSize =
                    16f

                setTextColor(
                    Color.DKGRAY
                )

                setPadding(
                    dp(16),
                    dp(4),
                    dp(16),
                    dp(4)
                )
            }

        selectionText =
            TextView(this).apply {
                text =
                    "Long-press text, then drag to select."

                textSize =
                    14f

                setTextColor(
                    Color.DKGRAY
                )

                setPadding(
                    dp(16),
                    dp(4),
                    dp(16),
                    dp(8)
                )
            }

        progressBar =
            ProgressBar(this).apply {
                visibility =
                    ProgressBar.GONE
            }

        documentViewport =
            DocumentViewport(this)

        documentViewport.setListener(
            object :
                DocumentViewport.Listener {

                override fun onSelectionChanged(
                    selection: SelectionResult
                ) {
                    val normalizedText =
                        selection.selectedText
                            .replace(
                                '\n',
                                ' '
                            )
                            .replace(
                                Regex("\\s+"),
                                " "
                            )
                            .trim()

                    val preview =
                        if (
                            normalizedText.length >
                                240
                        ) {
                            normalizedText.take(
                                240
                            ) + "…"
                        } else {
                            normalizedText
                        }

                    selectionText.text =
                        "Page ${
                            selection.pageIndex + 1
                        } • characters ${
                            selection.range.startCharacter
                        }–${
                            selection.range.endCharacter
                        } • $preview"

                    android.util.Log.i(
                        "DocumentWorkspace",
                        "TEXT_SELECTION " +
                            "page=${selection.pageIndex} " +
                            "start=${selection.range.startCharacter} " +
                            "end=${selection.range.endCharacter} " +
                            "length=${selection.range.length}"
                    )
                }

                override fun onSelectionCleared() {
                    selectionText.text =
                        "Long-press text, then drag to select."
                }
            }
        )

        root.addView(
            toolbar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        root.addView(
            statusText,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        root.addView(
            selectionText,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        root.addView(
            progressBar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        root.addView(
            documentViewport,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        setContentView(root)
    }

    private fun openPdfPicker() {
        val intent =
            Intent(
                Intent.ACTION_OPEN_DOCUMENT
            ).apply {
                addCategory(
                    Intent.CATEGORY_OPENABLE
                )

                type =
                    "application/pdf"

                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )

                addFlags(
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                )
            }

        startActivityForResult(
            intent,
            OPEN_DOCUMENT_REQUEST_CODE
        )
    }

    @Deprecated(
        "Use Activity Result APIs when the project migrates."
    )
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(
            requestCode,
            resultCode,
            data
        )

        if (
            requestCode !=
                OPEN_DOCUMENT_REQUEST_CODE ||
            resultCode != RESULT_OK
        ) {
            return
        }

        val uri =
            data?.data ?: return

        try {
            val takeFlags =
                data.flags and
                    (
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        )

            if (takeFlags != 0) {
                contentResolver
                    .takePersistableUriPermission(
                        uri,
                        takeFlags and
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
            }
        } catch (
            _: SecurityException
        ) {
            // Current URI permission remains valid for this session.
        }

        loadPdf(uri)
    }

    private fun loadPdf(
        uri: Uri
    ) {
        openButton.isEnabled =
            false

        progressBar.visibility =
            ProgressBar.VISIBLE

        statusText.text =
            "Opening PDF…"

        selectionText.text =
            "Long-press text, then drag to select."

        documentViewport.clearPages()

        clearRenderedBitmaps()

        activityScope.launch {
            var openedHandle:
                DocumentHandle? = null

            try {
                documentHandle?.let {
                    previousHandle ->

                    withContext(
                        Dispatchers.IO
                    ) {
                        documentEngine.close(
                            previousHandle
                        )
                    }
                }

                documentHandle =
                    null

                val result =
                    withContext(
                        Dispatchers.IO
                    ) {
                        val handle =
                            documentEngine.open(
                                DocumentSource(
                                    uri =
                                        uri.toString(),
                                    displayName =
                                        resolveDisplayName(
                                            uri
                                        )
                                )
                            )

                        openedHandle =
                            handle

                        val pageCount =
                            documentEngine.pageCount(
                                handle
                            )

                        require(
                            pageCount > 0
                        ) {
                            "The selected PDF contains no pages."
                        }

                        handle to pageCount
                    }

                documentHandle =
                    result.first

                openedHandle =
                    null

                val handle =
                    result.first

                val pageCount =
                    result.second

                val pages =
                    ArrayList<DocumentViewport.Page>()

                for (
                    pageIndex in
                    0 until pageCount
                ) {
                    statusText.text =
                        "Loading page ${
                            pageIndex + 1
                        } of $pageCount…"

                    val pageData =
                        withContext(
                            Dispatchers.IO
                        ) {
                            val renderedPage =
                                documentEngine.render(
                                    handle,
                                    pageIndex,
                                    RenderViewport(
                                        widthPixels =
                                            RENDER_WIDTH_PIXELS,
                                        heightPixels =
                                            RENDER_HEIGHT_PIXELS,
                                        scale = 1.0f
                                    )
                                )

                            val pageText =
                                documentEngine.extractText(
                                    handle,
                                    pageIndex
                                )

                            renderedPage to
                                pageText
                        }

                    displayedBitmaps +=
                        pageData.first.bitmap

                    pageTexts +=
                        pageData.second

                    pages +=
                        DocumentViewport.Page(
                            bitmap =
                                pageData.first.bitmap,
                            text =
                                pageData.second
                        )

                    android.util.Log.i(
                        "DocumentWorkspace",
                        "PAGE_READY " +
                            "page=$pageIndex " +
                            "textLength=${
                                pageData.second.text.length
                            } " +
                            "characters=${
                                pageData.second.characters.size
                            }"
                    )
                }

                documentViewport.setPages(
                    pages
                )

                statusText.text =
                    "Page 1 of $pageCount • " +
                        "${
                            pageTexts.sumOf {
                                it.text.length
                            }
                        } text chars"

                android.util.Log.i(
                    "DocumentWorkspace",
                    "PDF_LOAD_SUCCESS pages=$pageCount"
                )
            } catch (
                cancelled: CancellationException
            ) {
                android.util.Log.i(
                    "DocumentWorkspace",
                    "PDF_LOAD_CANCELLED"
                )

                throw cancelled
            } catch (
                error: Throwable
            ) {
                android.util.Log.e(
                    "DocumentWorkspace",
                    "PDF_LOAD_FAILURE " +
                        "${error.javaClass.simpleName}: " +
                        "${error.message}",
                    error
                )

                openedHandle?.let {
                    handle ->

                    try {
                        withContext(
                            Dispatchers.IO
                        ) {
                            documentEngine.close(
                                handle
                            )
                        }
                    } catch (
                        closeError: Throwable
                    ) {
                        android.util.Log.e(
                            "DocumentWorkspace",
                            "PDF_CLOSE_AFTER_FAILURE_FAILED",
                            closeError
                        )
                    }
                }

                openedHandle =
                    null

                documentHandle =
                    null

                documentViewport.clearPages()

                clearRenderedBitmaps()

                statusText.text =
                    "Unable to open PDF: " +
                        (
                            error.message
                                ?: error.javaClass.simpleName
                            )

                selectionText.text =
                    "PDF loading failed."
            } finally {
                progressBar.visibility =
                    ProgressBar.GONE

                openButton.isEnabled =
                    true

                android.util.Log.i(
                    "DocumentWorkspace",
                    "PDF_LOAD_FINISHED"
                )
            }
        }
    }

    private fun clearRenderedBitmaps() {
        displayedBitmaps.forEach {
            bitmap ->

            if (
                !bitmap.isRecycled
            ) {
                bitmap.recycle()
            }
        }

        displayedBitmaps.clear()
        pageTexts.clear()
    }

    private fun resolveDisplayName(
        uri: Uri
    ): String {
        val projection =
            arrayOf(
                android.provider.OpenableColumns
                    .DISPLAY_NAME
            )

        contentResolver.query(
            uri,
            projection,
            null,
            null,
            null
        )?.use {
            cursor ->

            if (
                cursor.moveToFirst()
            ) {
                val index =
                    cursor.getColumnIndex(
                        android.provider.OpenableColumns
                            .DISPLAY_NAME
                    )

                if (index >= 0) {
                    val name =
                        cursor.getString(
                            index
                        )

                    if (
                        !name.isNullOrBlank()
                    ) {
                        return name
                    }
                }
            }
        }

        return uri.lastPathSegment
            ?.substringAfterLast('/')
            ?.ifBlank { null }
            ?: "PDF document"
    }

    private fun dp(
        value: Int
    ): Int {
        return (
            value *
                resources.displayMetrics.density
            ).toInt()
    }

    override fun onDestroy() {
        documentViewport.clearPages()

        clearRenderedBitmaps()

        val handle =
            documentHandle

        documentHandle =
            null

        if (handle != null) {
            activityScope.launch(
                Dispatchers.IO
            ) {
                try {
                    documentEngine.close(
                        handle
                    )
                } catch (
                    error: Throwable
                ) {
                    android.util.Log.e(
                        "DocumentWorkspace",
                        "PDF_CLOSE_ON_DESTROY_FAILED",
                        error
                    )
                }
            }
        }

        activityScope.cancel()

        super.onDestroy()
    }
}
