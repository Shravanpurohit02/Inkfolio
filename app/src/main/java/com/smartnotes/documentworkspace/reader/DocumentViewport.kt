package com.smartnotes.documentworkspace.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.smartnotes.core.model.PageText
import com.smartnotes.document.selection.SelectionEngine
import com.smartnotes.document.selection.SelectionResult
import kotlin.math.max
import kotlin.math.min

class DocumentViewport(
    context: Context
) : View(context) {

    data class Page(
        val bitmap: Bitmap,
        val text: PageText
    )

    interface Listener {
        fun onSelectionChanged(
            selection: SelectionResult
        )

        fun onSelectionCleared()
    }

    companion object {
        private const val MIN_ZOOM = 1.0f
        private const val MAX_ZOOM = 5.0f

        private const val PAGE_HORIZONTAL_PADDING_DP = 8
        private const val PAGE_LABEL_HEIGHT_DP = 28
        private const val PAGE_GAP_DP = 12

        private const val SELECTION_ALPHA = 72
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

    fun setPages(
        newPages: List<Page>
    ) {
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

        pages.forEachIndexed { index, page ->

            val rect =
                pageRects[index]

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

            canvas.drawBitmap(
                page.bitmap,
                null,
                bitmapRect,
                bitmapPaint
            )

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

        drawSelection(
            canvas
        )

        canvas.restore()
    }

    private fun drawSelection(
        canvas: Canvas
    ) {
        if (
            selectionPage < 0 ||
            selectionPage >= pages.size ||
            selectionStart < 0 ||
            selectionEnd < 0
        ) {
            return
        }

        val page =
            pages[selectionPage]

        val pageRect =
            pageRects[selectionPage]

        val start =
            min(
                selectionStart,
                selectionEnd
            )

        val end =
            max(
                selectionStart,
                selectionEnd
            )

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

        val scaleX =
            bitmapRect.width() /
                page.bitmap.width.toFloat()

        val scaleY =
            bitmapRect.height() /
                page.bitmap.height.toFloat()

        page.text.characters
            .filter {
                it.characterIndex in start..end
            }
            .forEach { character ->

                val source =
                    character.rect

                /*
                 * Use the actual character geometry.
                 * No artificial line-height expansion.
                 * Bitmap and highlight share the same transform.
                 */
                val left =
                    bitmapRect.left +
                        source.left.toFloat() *
                        scaleX

                val top =
                    bitmapRect.top +
                        source.top.toFloat() *
                        scaleY

                val right =
                    bitmapRect.left +
                        source.right.toFloat() *
                        scaleX

                val bottom =
                    bitmapRect.top +
                        source.bottom.toFloat() *
                        scaleY

                canvas.drawRect(
                    left,
                    top,
                    max(
                        right,
                        left + 1f
                    ),
                    max(
                        bottom,
                        top + 1f
                    ),
                    selectionPaint
                )
            }
    }

    override fun onTouchEvent(
        event: MotionEvent
    ): Boolean {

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
                    page.bitmap.width.toFloat() /
                    bitmapRect.width()

            val bitmapY =
                (
                    documentY -
                        bitmapRect.top
                    ) *
                    page.bitmap.height.toFloat() /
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
                    it.bitmap.width
                }
            ).toFloat()

        var currentY = 0f

        pages.forEach { page ->

            val pageHeight =
                pageWidth *
                    page.bitmap.height.toFloat() /
                    page.bitmap.width.toFloat()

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

            currentY +=
                totalHeight +
                    dp(
                        PAGE_GAP_DP
                    )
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
