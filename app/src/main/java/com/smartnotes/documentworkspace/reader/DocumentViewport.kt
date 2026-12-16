package com.smartnotes.documentworkspace.reader

import com.smartnotes.documentworkspace.ink.PartialStrokeEraser
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.smartnotes.core.model.AnnotationSpace
import com.smartnotes.core.model.InkTool
import com.smartnotes.core.model.PageText
import com.smartnotes.core.model.SourceAnchor
import com.smartnotes.core.model.Stroke
import com.smartnotes.core.model.StrokeId
import com.smartnotes.core.model.StrokePoint
import com.smartnotes.document.selection.SelectionEngine
import com.smartnotes.document.selection.SelectionResult
import kotlin.math.max
import kotlin.math.min
import com.smartnotes.core.model.DocumentId
import com.smartnotes.core.model.TextRange
import com.smartnotes.core.model.TextRect
import com.smartnotes.documentworkspace.input.StylusInputLayer

class DocumentViewport(
    context: Context
) : View(context) {

    data class Page(
        val widthPixels: Int,
        val heightPixels: Int,
        var text: PageText,
        var bitmap: Bitmap? = null,
        var searchHighlightRects: List<TextRect>? = null
    ) {
        init {
            require(widthPixels > 0)
            require(heightPixels > 0)
        }
    }

    data class DocumentStroke(
        val pageIndex: Int,
        val stroke: Stroke
    ) {
        init {
            require(pageIndex >= 0)
            require(
                stroke.coordinateSpace ==
                    AnnotationSpace.DOCUMENT
            )
        }
    }

    interface Listener {
        fun onSelectionChanged(
            selection: SelectionResult
        )

        fun onSelectionCleared()

        fun onAnnotationsChanged() {}

        fun onViewportChanged() {}
    }

    companion object {
        private const val MIN_ZOOM = 1.0f
        private const val MAX_ZOOM = 5.0f

        private const val PAGE_HORIZONTAL_PADDING_DP = 8
        private const val PAGE_LABEL_HEIGHT_DP = 28
        private const val PAGE_GAP_DP = 12
        private const val COMPARE_MODE_GAP_DP = 2 // Minimal gap for pinch-to-compare

        private const val SELECTION_ALPHA = 72
        private const val SEARCH_HIGHLIGHT_ALPHA = 120
        private const val PEN_WIDTH = 2.5f
        private const val HIGHLIGHTER_WIDTH = 18f
        private const val PEN_OPACITY = 1f
        private const val HIGHLIGHTER_OPACITY = 0.32f
        private const val PEN_COLOR = 0xFF202020.toInt()
        private const val HIGHLIGHTER_COLOR = 0xFFFFD54F.toInt()
        private const val ERASER_RADIUS = 18f
        private const val ERASER_HIT_PADDING = 8f
    }

    private val bitmapPaint =
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private val pagePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            setARGB(
                255,
                255,
                255,
                255
            )
        }

    private val selectionPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            setARGB(
                SELECTION_ALPHA,
                255,
                225,
                0
            )
        }

    private val searchHighlightPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            setARGB(
                SEARCH_HIGHLIGHT_ALPHA,
                255,
                200,
                0
            )
        }

    private val labelPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = dp(13).toFloat()
            setARGB(
                255,
                80,
                80,
                80
            )
        }

    private val pages =
        ArrayList<Page>()

    private val pageRects =
        ArrayList<RectF>()

    private val selectionEngine =
        SelectionEngine()

    private var listener: Listener? = null

    private var zoom = MIN_ZOOM

    /** When true, pages are collapsed with minimal gap for comparing distant pages. */
    private var compareMode = false

    private var contentWidth = 0f
    private var contentHeight = 0f

    private var scrollXPosition = 0f
    private var scrollYPosition = 0f

    private var selectionPage = -1
    private var selectionStart = -1
    private var selectionEnd = -1

    private var selecting = false

    private var scaleInProgress = false

    private var lastTouchX = 0f
    private var lastTouchY = 0f

    private var activeInkTool: InkTool? = null

    /** Custom ink color for PEN/HIGHLIGHTER strokes; null means tool default. */
    private var currentInkColor: Int? = null

    /** Custom stroke width for PEN/HIGHLIGHTER strokes; null means tool default. */
    private var currentInkWidth: Float? = null

    private var fingerNavigationInProgress = false
    private val strokes = ArrayList<Stroke>()
    private var activeStroke: Stroke? = null
    private var activeStrokePage = -1

    private val annotationUndoStack =
        ArrayDeque<List<Stroke>>()

    private val annotationRedoStack =
        ArrayDeque<List<Stroke>>()

    private var annotationGestureBefore: List<Stroke>? = null

    private var selectedAnnotationId: StrokeId? = null

    private val scaleDetector =
        ScaleGestureDetector(
            context,
            object :
                ScaleGestureDetector.SimpleOnScaleGestureListener() {

                override fun onScaleBegin(
                    detector: ScaleGestureDetector
                ): Boolean {
                    scaleInProgress = true
                    selecting = false

                    parent.requestDisallowInterceptTouchEvent(
                        true
                    )

                    return true
                }

                override fun onScale(
                    detector: ScaleGestureDetector
                ): Boolean {
                    val oldZoom = zoom

                    val newZoom =
                        (
                            zoom *
                                detector.scaleFactor
                            ).coerceIn(
                                MIN_ZOOM,
                                MAX_ZOOM
                            )

                    if (newZoom == oldZoom) {
                        return true
                    }

                    val focusX =
                        detector.focusX

                    val focusY =
                        detector.focusY

                    val contentFocusX =
                        (
                            scrollXPosition +
                                focusX
                            ) / oldZoom

                    val contentFocusY =
                        (
                            scrollYPosition +
                                focusY
                            ) / oldZoom

                    zoom = newZoom

                    scrollXPosition =
                        contentFocusX *
                            zoom -
                            focusX

                    scrollYPosition =
                        contentFocusY *
                            zoom -
                            focusY

                    clampScroll()

                    listener?.onViewportChanged()

                    invalidate()

                    return true
                }

                override fun onScaleEnd(
                    detector: ScaleGestureDetector
                ) {
                    scaleInProgress = false

                    parent.requestDisallowInterceptTouchEvent(
                        false
                    )
                }
            }
        )

    private val gestureDetector =
        GestureDetector(
            context,
            object :
                GestureDetector.SimpleOnGestureListener() {

                override fun onDown(
                    event: MotionEvent
                ): Boolean {
                    lastTouchX = event.x
                    lastTouchY = event.y
                    return true
                }

                override fun onLongPress(
                    event: MotionEvent
                ) {
                    if (scaleInProgress) {
                        return
                    }

                    val location =
                        findCharacter(
                            event.x,
                            event.y
                        ) ?: return

                    selectionPage =
                        location.first

                    selectionStart =
                        location.second

                    selectionEnd =
                        location.second

                    selecting = true

                    parent.requestDisallowInterceptTouchEvent(
                        true
                    )

                    dispatchSelection()

                    invalidate()
                }

                override fun onScroll(
                    event1: MotionEvent?,
                    event2: MotionEvent,
                    distanceX: Float,
                    distanceY: Float
                ): Boolean {
                    if (
                        scaleInProgress ||
                        selecting
                    ) {
                        return true
                    }

                    scrollXPosition +=
                        distanceX

                    scrollYPosition +=
                        distanceY

                    clampScroll()

                    listener?.onViewportChanged()

                    invalidate()

                    return true
                }
            }
        )

    init {
        setBackgroundColor(
            android.graphics.Color.rgb(
                245,
                245,
                245
            )
        )

        isFocusable = true
    }

    fun setListener(
        listener: Listener?
    ) {
        this.listener = listener
    }

    fun isPointInsideCurrentSelection(
        viewX: Float,
        viewY: Float
    ): Boolean {
        if (
            selectionPage < 0 ||
            selectionStart < 0 ||
            selectionEnd < 0
        ) {
            return false
        }

        val hit =
            findCharacter(
                viewX,
                viewY
            ) ?: return false

        if (hit.first != selectionPage) {
            return false
        }

        val start =
            minOf(
                selectionStart,
                selectionEnd
            )

        val end =
            maxOf(
                selectionStart,
                selectionEnd
            )

        return hit.second in start..end
    }

    fun sourceAnchorCenterInView(
        anchor: SourceAnchor
    ): PointF? {
        if (
            anchor.pageIndex !in pages.indices ||
            anchor.rectangles.isEmpty()
        ) {
            return null
        }

        val page = pages[anchor.pageIndex]

        val pageRect =
            pageRects.getOrNull(anchor.pageIndex)
                ?: return null

        if (
            page.widthPixels <= 0 ||
            page.heightPixels <= 0
        ) {
            return null
        }

        val left =
            anchor.rectangles.minOfOrNull { it.left }
                ?: return null

        val top =
            anchor.rectangles.minOfOrNull { it.top }
                ?: return null

        val right =
            anchor.rectangles.maxOfOrNull { it.right }
                ?: return null

        val bottom =
            anchor.rectangles.maxOfOrNull { it.bottom }
                ?: return null

        val bitmapTop =
            pageRect.top +
                dp(PAGE_LABEL_HEIGHT_DP)

        val bitmapHeight =
            pageRect.height() -
                dp(PAGE_LABEL_HEIGHT_DP)

        val scaleX =
            pageRect.width() /
                page.widthPixels.toFloat()

        val scaleY =
            bitmapHeight /
                page.heightPixels.toFloat()

        val centerBitmapX =
            ((left + right) / 2.0).toFloat()

        val centerBitmapY =
            ((top + bottom) / 2.0).toFloat()

        val contentX =
            pageRect.left +
                centerBitmapX * scaleX

        val contentY =
            bitmapTop +
                centerBitmapY * scaleY

        return PointF(
            contentX * zoom -
                scrollXPosition,
            contentY * zoom -
                scrollYPosition
        )
    }

    fun sourceAnchorAt(
        documentId: DocumentId,
        viewX: Float,
        viewY: Float
    ): SourceAnchor? {
        val location =
            findCharacter(
                viewX,
                viewY
            ) ?: return null

        val pageIndex =
            location.first

        val characterIndex =
            location.second

        val page =
            pages.getOrNull(
                pageIndex
            ) ?: return null

        val character =
            page.text.characters.firstOrNull {
                it.characterIndex == characterIndex
            } ?: return null

        val selectedText =
            page.text.text.substring(
                characterIndex,
                characterIndex + 1
            )

        if (selectedText.isEmpty()) {
            return null
        }

        val contextWindow =
            80

        val contextBeforeStart =
            maxOf(
                0,
                characterIndex - contextWindow
            )

        val contextAfterEnd =
            minOf(
                page.text.text.length,
                characterIndex + 1 + contextWindow
            )

        val contextBefore =
            page.text.text.substring(
                contextBeforeStart,
                characterIndex
            )

        val contextAfter =
            page.text.text.substring(
                characterIndex + 1,
                contextAfterEnd
            )

        val digest =
            java.security.MessageDigest.getInstance(
                "SHA-256"
            )

        val fingerprint =
            digest
                .digest(
                    selectedText.toByteArray(
                        Charsets.UTF_8
                    )
                )
                .joinToString("") {
                    "%02x".format(it)
                }

        return SourceAnchor(
            documentId = documentId,
            pageIndex = pageIndex,
            range =
                TextRange(
                    startCharacter =
                        characterIndex,
                    endCharacter =
                        characterIndex + 1
                ),
            selectedText = selectedText,
            rectangles =
                listOf(
                    TextRect(
                        left = character.rect.left,
                        top = character.rect.top,
                        right = character.rect.right,
                        bottom = character.rect.bottom
                    )
                ),
            contextBefore = contextBefore,
            contextAfter = contextAfter,
            textFingerprint = fingerprint
        )
    }

    fun setPages(
        newPages: List<Page>
    ) {
        pages.forEach { page ->
            page.bitmap?.let { bitmap ->
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
        }

        pages.clear()
        pages.addAll(newPages)

        selectionPage = -1
        selectionStart = -1
        selectionEnd = -1
        selecting = false

        zoom = MIN_ZOOM
        scrollXPosition = 0f
        scrollYPosition = 0f

        rebuildPageRects()

        listener?.onSelectionCleared()

        invalidate()
    }

    fun clearPages() {
        pages.forEach { page ->
            page.bitmap?.let { bitmap ->
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
            page.bitmap = null
        }

        pages.clear()
        pageRects.clear()

        selectionPage = -1
        selectionStart = -1
        selectionEnd = -1
        selecting = false

        zoom = MIN_ZOOM
        scrollXPosition = 0f
        scrollYPosition = 0f

        contentWidth = 0f
        contentHeight = 0f

        invalidate()
    }

    override fun onSizeChanged(
        width: Int,
        height: Int,
        oldWidth: Int,
        oldHeight: Int
    ) {
        super.onSizeChanged(
            width,
            height,
            oldWidth,
            oldHeight
        )

        rebuildPageRects()
        clampScroll()
    }

    fun currentZoom(): Float =
        zoom

    fun visiblePageIndices(): List<Int> {
        if (
            pages.isEmpty() ||
            height <= 0
        ) {
            return emptyList()
        }

        val visibleTop =
            scrollYPosition / zoom

        val visibleBottom =
            (
                scrollYPosition +
                    height
                ) / zoom

        return pageRects.mapIndexedNotNull { index, rect ->
            if (
                rect.bottom >= visibleTop &&
                rect.top <= visibleBottom
            ) {
                index
            } else {
                null
            }
        }
    }

    /**
     * Scrolls the viewport so the given page is centered (or as close as
     * possible) within the visible area.
     */
    fun scrollToPage(pageIndex: Int) {
        require(pageIndex in pages.indices) {
            "Page index is outside the loaded document."
        }

        if (height <= 0 || zoom <= 0f) return

        val rect = pageRects[pageIndex]
        val viewportHeightUnscaled = height.toFloat() / zoom

        // Center the page vertically in the viewport.
        val targetScrollYUnscaled =
            (rect.top + rect.bottom) / 2 - viewportHeightUnscaled / 2

        val maxScrollYUnscaled =
            (contentHeight * zoom - height.toFloat()).coerceAtLeast(0f) / zoom

        scrollYPosition =
            targetScrollYUnscaled
                .coerceAtLeast(0f)
                .coerceAtMost(maxScrollYUnscaled) *
                zoom

        invalidate()
    }

    /**
     * Enables or disables compare mode (pinch-to-compare).
     * In compare mode, pages are rendered with minimal vertical gap
     * so distant pages can be viewed side by side.
     */
    fun setCompareMode(enabled: Boolean) {
        if (compareMode != enabled) {
            compareMode = enabled
            rebuildPageRects()
            clampScroll()
            invalidate()
        }
    }

    fun isCompareMode(): Boolean = compareMode

    /**
     * Toggles compare mode.
     */
    fun toggleCompareMode(): Boolean {
        setCompareMode(!compareMode)
        return compareMode
    }

    fun setPageBitmap(
        pageIndex: Int,
        bitmap: Bitmap
    ) {
        require(pageIndex in pages.indices) {
            "Page index is outside the loaded document."
        }

        require(!bitmap.isRecycled) {
            "Cannot attach a recycled bitmap."
        }

        val previousBitmap = pages[pageIndex].bitmap

        if (
            previousBitmap !== bitmap &&
            previousBitmap != null &&
            !previousBitmap.isRecycled
        ) {
            previousBitmap.recycle()
        }

        pages[pageIndex].bitmap = bitmap

        invalidate()
    }


    fun setPageText(
        pageIndex: Int,
        pageText: com.smartnotes.core.model.PageText
    ) {
        if (pageIndex !in pages.indices) {
            return
        }

        require(pageText.pageIndex == pageIndex) {
            "Page text index does not match the target page."
        }

        pages[pageIndex].text = pageText
        invalidate()
    }

    fun setSearchHighlight(
        pageIndex: Int,
        rects: List<TextRect>
    ) {
        if (pageIndex !in pages.indices) {
            return
        }
        pages[pageIndex].searchHighlightRects = rects
        invalidate()
    }

    fun clearSearchHighlight() {
        for (page in pages) {
            page.searchHighlightRects = null
        }
        invalidate()
    }

    fun clearPageBitmap(
        pageIndex: Int
    ) {
        if (pageIndex !in pages.indices) {
            return
        }

        val bitmap = pages[pageIndex].bitmap

        if (
            bitmap != null &&
            !bitmap.isRecycled
        ) {
            bitmap.recycle()
        }

        pages[pageIndex].bitmap = null

        invalidate()
    }

    override fun onDraw(
        canvas: Canvas
    ) {
        super.onDraw(canvas)

        if (pages.isEmpty()) {
            return
        }

        canvas.save()

        canvas.scale(
            zoom,
            zoom
        )

        canvas.translate(
            -scrollXPosition / zoom,
            -scrollYPosition / zoom
        )

        // Only draw pages that are currently visible (frustum culling).
        // This dramatically improves performance for documents with many pages.
        val visibleIndices = visiblePageIndices()
        if (visibleIndices.isEmpty()) {
            canvas.restore()
            return
        }

        for (index in visibleIndices) {
            val page = pages[index]
            val rect = pageRects[index]

            canvas.drawRect(
                rect,
                pagePaint
            )

            val bitmapRect =
                RectF(
                    rect.left,
                    rect.top +
                        dp(
                            PAGE_LABEL_HEIGHT_DP
                        ),
                    rect.right,
                    rect.bottom
                )

            page.bitmap?.let { bitmap ->
                if (!bitmap.isRecycled) {
                    canvas.drawBitmap(
                        bitmap,
                        null,
                        bitmapRect,
                        bitmapPaint
                    )
                }
            }

            if (selectionPage == index) {
                drawTextSelection(
                    canvas,
                    page,
                    bitmapRect
                )
            }

            // Draw search highlights for this page
            page.searchHighlightRects?.forEach { textRect ->
                val highlightRect = RectF(
                    textRect.left.toFloat(),
                    bitmapRect.top + textRect.top.toFloat(),
                    textRect.right.toFloat(),
                    bitmapRect.top + textRect.bottom.toFloat()
                )
                canvas.drawRect(highlightRect, searchHighlightPaint)
            }

            canvas.drawText(
                "Page ${index + 1} of ${pages.size}",
                rect.left +
                    dp(
                        PAGE_HORIZONTAL_PADDING_DP
                    ),
                rect.top +
                    dp(19),
                labelPaint
            )
        }

        drawStrokes(
            canvas
        )

        canvas.restore()
    }
    private fun drawTextSelection(
        canvas: Canvas,
        page: Page,
        bitmapRect: RectF
    ) {
        if (page.widthPixels <= 0 || page.heightPixels <= 0) {
            return
        }

        val start =
            minOf(
                selectionStart,
                selectionEnd
            )

        val end =
            maxOf(
                selectionStart,
                selectionEnd
            )

        if (start == end) {
            return
        }

        val scaleX =
            bitmapRect.width() /
                page.widthPixels.toFloat()

        val scaleY =
            bitmapRect.height() /
                page.heightPixels.toFloat()

        page.text.characters.forEach { character ->
            if (
                character.characterIndex < start ||
                character.characterIndex >= end
            ) {
                return@forEach
            }

            val rect =
                character.rect

            val left =
                bitmapRect.left +
                    rect.left.toFloat() * scaleX

            val top =
                bitmapRect.top +
                    rect.top.toFloat() * scaleY

            val right =
                bitmapRect.left +
                    rect.right.toFloat() * scaleX

            val bottom =
                bitmapRect.top +
                    rect.bottom.toFloat() * scaleY

            if (
                right > left &&
                bottom > top
            ) {
                canvas.drawRect(
                    left,
                    top,
                    right,
                    bottom,
                    selectionPaint
                )
            }
        }
    }


    override fun onTouchEvent(
        event: MotionEvent
    ): Boolean {

        if (activeInkTool != null) {
            // Finger input remains navigation input while a drawing tool is selected.
            // If a finger/palm joins an in-progress stylus stroke, cancel that stroke
            // rather than committing a line across the unintended contact.
            if (activeStroke != null && event.pointerCount > 1) {
                activeStroke = null
                activeStrokePage = -1
                invalidate()
                return true
            }
            return handleAnnotationTouch(event)
        }

        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            lastTouchX = event.x
            lastTouchY = event.y

            parent.requestDisallowInterceptTouchEvent(true)

            return true
        }

        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            selecting = false
            scaleInProgress = true

            // Three-finger tap toggles compare mode
            if (event.pointerCount == 3) {
                toggleCompareMode()
                invalidate()
                return true
            }

            parent.requestDisallowInterceptTouchEvent(true)

            return true
        }

        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            if (
                event.pointerCount == 1 &&
                selecting &&
                !scaleInProgress
            ) {
                val location = findCharacter(
                    event.x,
                    event.y
                )

                if (
                    location != null &&
                    location.first == selectionPage
                ) {
                    selectionEnd = location.second
                    dispatchSelection()
                    invalidate()
                }

                parent.requestDisallowInterceptTouchEvent(true)

                return true
            }

            if (event.pointerCount > 1) {
                selecting = false

                parent.requestDisallowInterceptTouchEvent(true)

                return true
            }
        }

        if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
            selecting = false

            parent.requestDisallowInterceptTouchEvent(true)

            return true
        }

        if (event.actionMasked == MotionEvent.ACTION_UP) {
            if (selecting) {
                val location = findCharacter(
                    event.x,
                    event.y
                )

                if (
                    location != null &&
                    location.first == selectionPage
                ) {
                    selectionEnd = location.second
                    dispatchSelection()
                }

                selecting = false

                parent.requestDisallowInterceptTouchEvent(false)

                invalidate()

                return true
            }

            parent.requestDisallowInterceptTouchEvent(false)

            return true
        }

        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            selecting = false
            scaleInProgress = false

            parent.requestDisallowInterceptTouchEvent(false)

            return true
        }

        return true
    }

    fun setInkTool(tool: InkTool?) {
        if (activeStroke != null) {
            activeStroke = null
            activeStrokePage = -1
            invalidate()
        }

        activeInkTool = tool
        fingerNavigationInProgress = false
        selecting = false
        scaleInProgress = false
        parent.requestDisallowInterceptTouchEvent(false)
        invalidate()
    }

    fun getInkTool(): InkTool? = activeInkTool

    /**
     * Sets a custom ink color and/or stroke width for PEN and HIGHLIGHTER
     * strokes. Pass null for either argument to fall back to the tool default.
     */
    fun setInkStyle(color: Int?, width: Float?) {
        currentInkColor = color
        currentInkWidth = width
    }

    fun setStrokes(newStrokes: List<Stroke>) {
        require(newStrokes.all { it.coordinateSpace == AnnotationSpace.DOCUMENT }) {
            "DocumentViewport accepts only document-space strokes"
        }

        strokes.clear()
        strokes.addAll(newStrokes)
        activeStroke = null
        activeStrokePage = -1
        selectedAnnotationId = null
        clearAnnotationHistory()
        invalidate()
    }

    fun getStrokes(): List<Stroke> = strokes.toList()

    fun getSelectedAnnotationId(): StrokeId? =
        selectedAnnotationId

    fun selectAnnotationAt(
        viewX: Float,
        viewY: Float
    ): Boolean {
        val documentX =
            viewToDocumentX(viewX)

        val documentY =
            viewToDocumentY(viewY)

        val hit =
            findStrokeAt(
                documentX,
                documentY
            )

        selectedAnnotationId =
            hit?.id

        invalidate()
        return hit != null
    }

    fun clearAnnotationSelection() {
        if (selectedAnnotationId == null) {
            return
        }

        selectedAnnotationId = null
        invalidate()
    }

    fun deleteSelectedAnnotation(): Boolean {
        val selectedId =
            selectedAnnotationId
                ?: return false

        val index =
            strokes.indexOfFirst {
                it.id == selectedId
            }

        if (index < 0) {
            selectedAnnotationId = null
            invalidate()
            return false
        }

        recordAnnotationHistory()

        strokes.removeAt(index)
        selectedAnnotationId = null

        listener?.onAnnotationsChanged()
        invalidate()

        return true
    }

    fun canUndoAnnotations(): Boolean =
        annotationUndoStack.isNotEmpty()

    fun canRedoAnnotations(): Boolean =
        annotationRedoStack.isNotEmpty()

    fun undoAnnotations(): Boolean {
        val previous =
            annotationUndoStack.removeLastOrNull()
                ?: return false

        annotationRedoStack.addLast(strokes.toList())

        strokes.clear()
        strokes.addAll(previous)

        activeStroke = null
        activeStrokePage = -1
        annotationGestureBefore = null

        listener?.onAnnotationsChanged()
        invalidate()
        return true
    }

    fun redoAnnotations(): Boolean {
        val next =
            annotationRedoStack.removeLastOrNull()
                ?: return false

        annotationUndoStack.addLast(strokes.toList())

        strokes.clear()
        strokes.addAll(next)

        activeStroke = null
        activeStrokePage = -1
        annotationGestureBefore = null

        listener?.onAnnotationsChanged()
        invalidate()
        return true
    }

    fun clearAnnotationHistory() {
        annotationUndoStack.clear()
        annotationRedoStack.clear()
        annotationGestureBefore = null
    }

    private fun recordAnnotationHistory() {
        annotationUndoStack.addLast(strokes.toList())
        annotationRedoStack.clear()
    }

    fun getDocumentStrokes(): List<DocumentStroke> {
        return strokes.mapNotNull { stroke ->
            val pageIndex =
                findStrokePageIndex(stroke)

            if (pageIndex < 0) {
                null
            } else {
                DocumentStroke(
                    pageIndex = pageIndex,
                    stroke = stroke
                )
            }
        }
    }

    fun setDocumentStrokes(
        newStrokes: List<DocumentStroke>
    ) {
        require(
            newStrokes.all {
                it.pageIndex in pages.indices &&
                    it.stroke.coordinateSpace ==
                        AnnotationSpace.DOCUMENT
            }
        ) {
            "Document stroke page index or coordinate space is invalid"
        }

        strokes.clear()
        strokes.addAll(
            newStrokes.map { it.stroke }
        )

        activeStroke = null
        activeStrokePage = -1
        selectedAnnotationId = null
        clearAnnotationHistory()
        invalidate()
    }

    fun clearStrokes() {
        if (strokes.isEmpty()) return

        recordAnnotationHistory()

        strokes.clear()
        activeStroke = null
        activeStrokePage = -1

        listener?.onAnnotationsChanged()
        invalidate()
    }

    private fun handleAnnotationTouch(
        event: MotionEvent
    ): Boolean {
        val selectedTool = activeInkTool ?: return false
        val pointerIndex = when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> event.actionIndex
            else -> StylusInputLayer.stylusPointerIndex(event).takeIf { it >= 0 } ?: 0
        }
        val tool = StylusInputLayer.effectiveTool(
            selectedTool,
            event,
            pointerIndex.coerceIn(0, (event.pointerCount - 1).coerceAtLeast(0))
        )

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (StylusInputLayer.pointerKind(event, event.actionIndex) !in setOf(
                        StylusInputLayer.PointerKind.STYLUS,
                        StylusInputLayer.PointerKind.ERASER,
                        StylusInputLayer.PointerKind.FINGER
                    )
                ) {
                    activeStroke = null
                    activeStrokePage = -1
                    return true
                }
                selecting = false
                scaleInProgress = false
                parent.requestDisallowInterceptTouchEvent(true)

                val documentX = viewToDocumentX(event.x)
                val documentY = viewToDocumentY(event.y)
                val pageIndex = findAnnotationPage(
                    documentX,
                    documentY
                )

                if (tool == InkTool.ERASER) {
                    annotationGestureBefore =
                        strokes.toList()

                    eraseAt(
                        documentX,
                        documentY
                    )

                    return true
                }

                if (pageIndex < 0) {
                    activeStroke = null
                    activeStrokePage = -1
                    return true
                }

                val stroke = Stroke(
                    id = StrokeId.new(),
                    points = listOf(
                        StrokePoint(
                            x = documentX,
                            y = documentY,
                            pressure = event.getPressure(pointerIndex).coerceIn(0f, 1f),
                            timestampNanos = event.eventTime * 1_000_000L
                        )
                    ),
                    tool = tool,
                    width = widthForTool(tool),
                    opacity = opacityForTool(tool),
                    colorArgb = colorForTool(tool),
                    coordinateSpace = AnnotationSpace.DOCUMENT
                )

                activeStroke = stroke
                activeStrokePage = pageIndex
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount > 1) {
                    activeStroke = null
                    activeStrokePage = -1
                    return true
                }

                if (tool == InkTool.ERASER) {
                    StylusInputLayer.samples(
                        event = event,
                        pointerIndex = pointerIndex.coerceIn(0, (event.pointerCount - 1).coerceAtLeast(0)),
                        mapX = ::viewToDocumentX,
                        mapY = ::viewToDocumentY
                    ).forEach { sample ->
                        eraseAt(sample.x, sample.y)
                    }
                    return true
                }

                val current =
                    activeStroke ?: return true

                val points = ArrayList<StrokePoint>(current.points.size + event.historySize + 1)
                points.addAll(current.points)
                StylusInputLayer.samples(
                    event = event,
                    pointerIndex = pointerIndex.coerceIn(0, (event.pointerCount - 1).coerceAtLeast(0)),
                    mapX = ::viewToDocumentX,
                    mapY = ::viewToDocumentY
                ).forEach { sample ->
                    points.add(
                        StrokePoint(
                            x = sample.x,
                            y = sample.y,
                            pressure = sample.pressure,
                            timestampNanos = sample.timestampNanos
                        )
                    )
                }

                activeStroke =
                    current.copy(
                        points = points
                    )

                invalidate()
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (tool == InkTool.ERASER) {
                    val before =
                        annotationGestureBefore

                    annotationGestureBefore = null

                    if (
                        before != null &&
                        before != strokes.toList()
                    ) {
                        annotationUndoStack.addLast(before)
                        annotationRedoStack.clear()
                    }

                    parent.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                    return true
                }

                val completed = activeStroke
                activeStroke = null
                activeStrokePage = -1

                if (completed != null && completed.points.isNotEmpty()) {
                    recordAnnotationHistory()

                    strokes.add(completed)

                    listener?.onAnnotationsChanged()
                }

                parent.requestDisallowInterceptTouchEvent(false)
                invalidate()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                activeStroke = null
                activeStrokePage = -1
                annotationGestureBefore = null
                parent.requestDisallowInterceptTouchEvent(false)
                invalidate()
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_POINTER_UP -> {
                activeStroke = null
                activeStrokePage = -1
                return true
            }
        }

        return true
    }

    private fun drawStrokes(canvas: Canvas) {
        if (strokes.isEmpty() && activeStroke == null) return

        strokes.forEach { stroke ->
            drawStroke(canvas, stroke)

            if (stroke.id == selectedAnnotationId) {
                drawSelectedStroke(
                    canvas,
                    stroke
                )
            }
        }

        activeStroke?.let { stroke ->
            drawStroke(canvas, stroke)
        }
    }

    private fun drawStroke(
        canvas: Canvas,
        stroke: Stroke
    ) {
        if (stroke.points.isEmpty()) return

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = stroke.colorArgb
            alpha = (stroke.opacity * 255f).toInt().coerceIn(0, 255)
        }

        val path =
            buildSmoothStrokePath(
                stroke.points
            )

        val first =
            stroke.points.first()

        paint.strokeWidth =
            stroke.width

        if (stroke.points.size == 1) {
            canvas.drawCircle(
                first.x,
                first.y,
                stroke.width / 2f,
                paint
            )
        } else {
            canvas.drawPath(
                path,
                paint
            )
        }
    }

    private fun drawSelectedStroke(
        canvas: Canvas,
        stroke: Stroke
    ) {
        if (stroke.points.isEmpty()) {
            return
        }

        val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                color = 0xff1565c0.toInt()
                alpha = 180
                strokeWidth =
                    effectiveStrokeWidth(
                        stroke,
                        stroke.points
                            .map { it.pressure }
                            .average()
                            .toFloat()
                    ) + dpFloat(6f)
            }

        val path =
            buildSmoothStrokePath(
                stroke.points
            )

        val first =
            stroke.points.first()

        if (stroke.points.size == 1) {
            canvas.drawCircle(
                first.x,
                first.y,
                paint.strokeWidth / 2f,
                paint
            )
        } else {
            canvas.drawPath(
                path,
                paint
            )
        }
    }

    private fun buildSmoothStrokePath(
        points: List<StrokePoint>
    ): Path {
        val path = Path()

        if (points.isEmpty()) {
            return path
        }

        val first =
            points.first()

        path.moveTo(
            first.x,
            first.y
        )

        if (points.size == 1) {
            return path
        }

        if (points.size == 2) {
            val second =
                points[1]

            path.lineTo(
                second.x,
                second.y
            )

            return path
        }

        var current =
            points[1]

        for (index in 2 until points.size) {
            val next =
                points[index]

            val midpointX =
                (
                    current.x +
                        next.x
                    ) / 2f

            val midpointY =
                (
                    current.y +
                        next.y
                    ) / 2f

            path.quadTo(
                current.x,
                current.y,
                midpointX,
                midpointY
            )

            current = next
        }

        path.quadTo(
            current.x,
            current.y,
            current.x,
            current.y
        )

        return path
    }

    private fun effectiveStrokeWidth(
        stroke: Stroke,
        pressure: Float
    ): Float {
        val pressureFactor =
            0.55f + pressure.coerceIn(0f, 1f) * 0.45f

        return stroke.width * pressureFactor
    }

    private fun widthForTool(tool: InkTool): Float {
        return when (tool) {
            InkTool.PEN -> currentInkWidth ?: dpFloat(PEN_WIDTH)
            InkTool.HIGHLIGHTER -> currentInkWidth ?: dpFloat(HIGHLIGHTER_WIDTH)
            InkTool.ERASER -> dpFloat(ERASER_RADIUS)
        }
    }

    private fun opacityForTool(tool: InkTool): Float {
        return when (tool) {
            InkTool.PEN -> PEN_OPACITY
            InkTool.HIGHLIGHTER -> HIGHLIGHTER_OPACITY
            InkTool.ERASER -> 1f
        }
    }

    private fun colorForTool(tool: InkTool): Int {
        return when (tool) {
            InkTool.PEN -> currentInkColor ?: PEN_COLOR
            InkTool.HIGHLIGHTER -> currentInkColor ?: HIGHLIGHTER_COLOR
            InkTool.ERASER -> currentInkColor ?: PEN_COLOR
        }
    }

    private fun viewToDocumentX(viewX: Float): Float {
        return (scrollXPosition + viewX) / zoom
    }

    private fun viewToDocumentY(viewY: Float): Float {
        return (scrollYPosition + viewY) / zoom
    }

    private fun findAnnotationPage(
        documentX: Float,
        documentY: Float
    ): Int {
        pageRects.forEachIndexed { index, rect ->
            val bitmapTop =
                rect.top + dp(PAGE_LABEL_HEIGHT_DP)

            if (
                documentX >= rect.left &&
                documentX <= rect.right &&
                documentY >= bitmapTop &&
                documentY <= rect.bottom
            ) {
                return index
            }
        }

        return -1
    }

    private fun findStrokePageIndex(
        stroke: Stroke
    ): Int {
        val firstPoint =
            stroke.points.firstOrNull()
                ?: return -1

        return findAnnotationPage(
            firstPoint.x,
            firstPoint.y
        )
    }

    private fun findStrokeAt(
        documentX: Float,
        documentY: Float
    ): Stroke? {
        var bestStroke: Stroke? = null
        var bestDistance = Float.MAX_VALUE

        strokes.asReversed().forEach { stroke ->
            val threshold =
                dpFloat(8f) +
                    (
                        stroke.points.maxOfOrNull {
                            effectiveStrokeWidth(
                                stroke,
                                it.pressure
                            )
                        } ?: 0f
                    ) / 2f

            var strokeDistance =
                Float.MAX_VALUE

            stroke.points.forEach { point ->
                val distance =
                    kotlin.math.sqrt(
                        distanceSquared(
                            documentX,
                            documentY,
                            point.x,
                            point.y
                        )
                    )

                if (distance <= threshold) {
                    strokeDistance =
                        minOf(
                            strokeDistance,
                            distance
                        )
                }
            }

            if (strokeDistance < bestDistance) {
                bestDistance = strokeDistance
                bestStroke = stroke
            }
        }

        return bestStroke
    }

    private fun eraseAt(
        documentX: Float,
        documentY: Float
    ) {
        val radius = dpFloat(ERASER_RADIUS + ERASER_HIT_PADDING)
        val replacement = ArrayList<Stroke>(strokes.size)
        var changed = false

        strokes.forEach { stroke ->
            val remaining = PartialStrokeEraser.erase(
                stroke,
                documentX,
                documentY,
                radius
            )
            if (remaining.size != 1 || remaining.firstOrNull() !== stroke) {
                changed = true
            }
            replacement.addAll(remaining)
        }

        if (changed) {
            strokes.clear()
            strokes.addAll(replacement)
            invalidate()
            listener?.onAnnotationsChanged()
        }
    }

    private fun distanceSquared(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float
    ): Float {
        val dx = x1 - x2
        val dy = y1 - y2
        return dx * dx + dy * dy
    }

    private fun square(value: Float): Float {
        return value * value
    }

    private fun dpFloat(value: Float): Float {
        return value * resources.displayMetrics.density
    }

    private fun findCharacter(
        viewX: Float,
        viewY: Float
    ): Pair<Int, Int>? {

        if (pages.isEmpty()) {
            return null
        }

        val documentX =
            (
                scrollXPosition +
                    viewX
                ) / zoom

        val documentY =
            (
                scrollYPosition +
                    viewY
                ) / zoom

        for (pageIndex in pages.indices) {

            val pageRect =
                pageRects[pageIndex]

            val bitmapRect =
                RectF(
                    pageRect.left,
                    pageRect.top +
                        dp(
                            PAGE_LABEL_HEIGHT_DP
                        ),
                    pageRect.right,
                    pageRect.bottom
                )

            if (
                documentX <
                    bitmapRect.left ||
                documentX >
                    bitmapRect.right ||
                documentY <
                    bitmapRect.top ||
                documentY >
                    bitmapRect.bottom
            ) {
                continue
            }

            val page =
                pages[pageIndex]

            val bitmapX =
                (
                    documentX -
                        bitmapRect.left
                    ) *
                    page.widthPixels.toFloat() /
                    bitmapRect.width()

            val bitmapY =
                (
                    documentY -
                        bitmapRect.top
                    ) *
                    page.heightPixels.toFloat() /
                    bitmapRect.height()

            var bestIndex = -1
            var bestDistance =
                Float.MAX_VALUE

            for (
                character in
                page.text.characters
            ) {
                val rect =
                    character.rect

                if (
                    bitmapX >= rect.left &&
                    bitmapX <= rect.right &&
                    bitmapY >= rect.top &&
                    bitmapY <= rect.bottom
                ) {
                    return pageIndex to
                        character.characterIndex
                }

                val centerX =
                    (
                        rect.left +
                            rect.right
                        ) / 2.0

                val centerY =
                    (
                        rect.top +
                            rect.bottom
                        ) / 2.0

                val dx =
                    bitmapX -
                        centerX.toFloat()

                val dy =
                    bitmapY -
                        centerY.toFloat()

                val distance =
                    dx * dx +
                        dy * dy

                if (
                    distance <
                        bestDistance
                ) {
                    bestDistance =
                        distance

                    bestIndex =
                        character.characterIndex
                }
            }

            return if (
                bestIndex >= 0
            ) {
                pageIndex to bestIndex
            } else {
                null
            }
        }

        return null
    }

    private fun dispatchSelection() {
        if (
            selectionPage < 0 ||
            selectionPage >= pages.size ||
            selectionStart < 0 ||
            selectionEnd < 0
        ) {
            listener?.onSelectionCleared()
            return
        }

        val page =
            pages[selectionPage]

        try {
            val selection =
                selectionEngine.select(
                    pageText = page.text,
                    firstCharacterIndex =
                        selectionStart,
                    secondCharacterIndex =
                        selectionEnd
                )

            listener?.onSelectionChanged(
                selection
            )
        } catch (
            _: IllegalArgumentException
        ) {
            listener?.onSelectionCleared()
        }
    }

    fun focusSelection(
        pageIndex: Int,
        startCharacter: Int,
        endCharacter: Int
    ) {
        require(pageIndex in pages.indices) {
            "Page index is outside the loaded document."
        }
        require(startCharacter >= 0) {
            "Selection start must not be negative."
        }
        require(endCharacter > startCharacter) {
            "Selection range must not be empty."
        }

        val page = pages[pageIndex]

        require(endCharacter <= page.text.text.length) {
            "Selection end exceeds page text."
        }

        selectionPage = pageIndex
        selectionStart = startCharacter
        selectionEnd = endCharacter - 1
        selecting = false

        val pageRect = pageRects[pageIndex]

        val bitmapRect = RectF(
            pageRect.left,
            pageRect.top + dp(PAGE_LABEL_HEIGHT_DP),
            pageRect.right,
            pageRect.bottom
        )

        val scaleX =
            bitmapRect.width() / page.widthPixels.toFloat()

        val scaleY =
            bitmapRect.height() / page.heightPixels.toFloat()

        val selectedCharacters =
            page.text.characters.filter {
                it.characterIndex in startCharacter until endCharacter
            }

        require(selectedCharacters.isNotEmpty()) {
            "Selection contains no character geometry."
        }

        val left = selectedCharacters.minOf { it.rect.left }
        val top = selectedCharacters.minOf { it.rect.top }
        val right = selectedCharacters.maxOf { it.rect.right }
        val bottom = selectedCharacters.maxOf { it.rect.bottom }

        val centerX =
            bitmapRect.left +
                ((left + right) / 2.0).toFloat() * scaleX

        val centerY =
            bitmapRect.top +
                ((top + bottom) / 2.0).toFloat() * scaleY

        scrollXPosition =
            centerX * zoom - width / 2f

        scrollYPosition =
            centerY * zoom - height / 2f

        clampScroll()
        listener?.onViewportChanged()
        dispatchSelection()
        invalidate()
    }

    private fun rebuildPageRects() {
        pageRects.clear()

        if (pages.isEmpty()) {
            contentWidth = 0f
            contentHeight = 0f
            return
        }

        val availableWidth =
            max(
                1,
                width -
                    dp(
                        PAGE_HORIZONTAL_PADDING_DP * 2
                    )
            )

        val pageWidth =
            min(
                availableWidth,
                pages.maxOf {
                    it.widthPixels
                }
            ).toFloat()

        var currentY = 0f

        pages.forEach { page ->

            val pageHeight =
                pageWidth *
                    page.heightPixels.toFloat() /
                    page.widthPixels.toFloat()

            val totalHeight =
                dp(
                    PAGE_LABEL_HEIGHT_DP
                ) +
                    pageHeight

            val rect =
                RectF(
                    dp(
                        PAGE_HORIZONTAL_PADDING_DP
                    ).toFloat(),
                    currentY,
                    dp(
                        PAGE_HORIZONTAL_PADDING_DP
                    ).toFloat() +
                        pageWidth,
                    currentY +
                        totalHeight
                )

            pageRects += rect

            val gapDp = if (compareMode) COMPARE_MODE_GAP_DP else PAGE_GAP_DP
            currentY +=
                totalHeight +
                    dp(gapDp)
        }

        contentWidth =
            pageWidth +
                dp(
                    PAGE_HORIZONTAL_PADDING_DP * 2
                )

        contentHeight =
            currentY
    }

    private fun clampScroll() {
        val maxX =
            max(
                0f,
                contentWidth * zoom -
                    width.toFloat()
            )

        val maxY =
            max(
                0f,
                contentHeight * zoom -
                    height.toFloat()
            )

        scrollXPosition =
            scrollXPosition.coerceIn(
                0f,
                maxX
            )

        scrollYPosition =
            scrollYPosition.coerceIn(
                0f,
                maxY
            )
    }

    private fun dp(
        value: Int
    ): Int {
        return (
            value *
                resources.displayMetrics.density
            ).toInt()
    }
}
