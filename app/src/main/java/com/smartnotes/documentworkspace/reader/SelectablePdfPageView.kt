package com.smartnotes.documentworkspace.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.smartnotes.core.model.PageText
import com.smartnotes.document.selection.SelectionEngine
import com.smartnotes.document.selection.SelectionResult
import kotlin.math.max
import kotlin.math.min

class SelectablePdfPageView(
    context: Context
) : View(context) {

    interface Listener {
        fun onSelectionChanged(
            view: SelectablePdfPageView,
            selection: SelectionResult
        )

        fun onSelectionCleared(
            view: SelectablePdfPageView
        )
    }

    companion object {
        private const val MIN_ZOOM = 1.0f
        private const val MAX_ZOOM = 5.0f

        private const val LONG_PRESS_MS = 450L

        private const val HIGHLIGHT_ALPHA = 82

        private const val MIN_HIGHLIGHT_HEIGHT_DP = 14f

        private const val HIGHLIGHT_VERTICAL_PADDING = 0.18f
    }

    private val bitmapPaint =
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private val selectionPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            setARGB(
                HIGHLIGHT_ALPHA,
                255,
                225,
                0
            )
        }

    private val bitmapDestination =
        RectF()

    private val selectionEngine =
        SelectionEngine()

    private val handler =
        Handler(Looper.getMainLooper())

    private val scaleDetector =
        ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {

                override fun onScaleBegin(
                    detector: ScaleGestureDetector
                ): Boolean {
                    cancelPendingSelection()

                    parent.requestDisallowInterceptTouchEvent(true)

                    isZooming = true

                    return true
                }

                override fun onScale(
                    detector: ScaleGestureDetector
                ): Boolean {
                    val oldZoom = zoom

                    zoom = (
                        zoom *
                            detector.scaleFactor
                        ).coerceIn(
                            MIN_ZOOM,
                            MAX_ZOOM
                        )

                    if (zoom != oldZoom) {
                        requestLayout()
                        invalidate()
                    }

                    return true
                }

                override fun onScaleEnd(
                    detector: ScaleGestureDetector
                ) {
                    isZooming = false

                    parent.requestDisallowInterceptTouchEvent(false)
                }
            }
        )

    private var bitmap: Bitmap? = null

    private var pageText: PageText? = null

    private var listener: Listener? = null

    private var selectionStart = -1

    private var selectionEnd = -1

    private var zoom = 1.0f

    private var isZooming = false

    private var isSelecting = false

    private var selectionLongPressTriggered = false

    private var downX = 0f

    private var downY = 0f

    private val longPressRunnable =
        Runnable {
            if (
                !isZooming &&
                bitmap != null &&
                pageText != null
            ) {
                val index = characterAt(
                    downX,
                    downY
                )

                if (index >= 0) {
                    selectionStart = index
                    selectionEnd = index

                    isSelecting = true
                    selectionLongPressTriggered = true

                    parent.requestDisallowInterceptTouchEvent(
                        true
                    )

                    invalidate()
                    dispatchSelection()
                }
            }
        }

    fun setContent(
        bitmap: Bitmap,
        pageText: PageText?,
        listener: Listener
    ) {
        this.bitmap = bitmap
        this.pageText = pageText
        this.listener = listener

        selectionStart = -1
        selectionEnd = -1

        zoom = 1.0f
        isSelecting = false
        selectionLongPressTriggered = false

        requestLayout()
        invalidate()
    }

    fun clearContent() {
        cancelPendingSelection()

        bitmap = null
        pageText = null
        listener = null

        selectionStart = -1
        selectionEnd = -1

        zoom = 1.0f
        isSelecting = false

        invalidate()
    }

    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int
    ) {
        val currentBitmap = bitmap

        if (currentBitmap == null) {
            setMeasuredDimension(
                MeasureSpec.getSize(widthMeasureSpec),
                0
            )
            return
        }

        val availableWidth =
            MeasureSpec.getSize(widthMeasureSpec)

        val baseWidth =
            if (
                MeasureSpec.getMode(widthMeasureSpec) ==
                MeasureSpec.EXACTLY
            ) {
                availableWidth
            } else {
                min(
                    availableWidth,
                    currentBitmap.width
                )
            }

        val baseHeight =
            max(
                1,
                (
                    baseWidth.toFloat() *
                        currentBitmap.height.toFloat() /
                        currentBitmap.width.toFloat()
                    ).toInt()
            )

        val measuredWidth =
            max(
                1,
                (baseWidth * zoom).toInt()
            )

        val measuredHeight =
            max(
                1,
                (baseHeight * zoom).toInt()
            )

        setMeasuredDimension(
            measuredWidth,
            measuredHeight
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val currentBitmap =
            bitmap ?: return

        bitmapDestination.set(
            0f,
            0f,
            width.toFloat(),
            height.toFloat()
        )

        canvas.drawBitmap(
            currentBitmap,
            null,
            bitmapDestination,
            bitmapPaint
        )

        drawSelection(canvas)
    }

    private fun drawSelection(
        canvas: Canvas
    ) {
        val text =
            pageText ?: return

        if (
            selectionStart < 0 ||
            selectionEnd < 0
        ) {
            return
        }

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

        val scaleX =
            width.toFloat() /
                bitmapWidth().toFloat()

        val scaleY =
            height.toFloat() /
                bitmapHeight().toFloat()

        val selectedCharacters =
            text.characters.filter {
                it.characterIndex in start..end
            }

        if (selectedCharacters.isEmpty()) {
            return
        }

        val positiveHeights =
            selectedCharacters
                .map {
                    it.rect.height
                }
                .filter {
                    it > 0.5
                }

        val averageHeight =
            if (positiveHeights.isNotEmpty()) {
                positiveHeights.average()
            } else {
                12.0
            }

        val minimumHeight =
            dp(
                MIN_HIGHLIGHT_HEIGHT_DP
            ).toDouble() /
                scaleY.toDouble()

        val documentHighlightHeight =
            max(
                averageHeight,
                minimumHeight
            )

        selectedCharacters.forEach { character ->

            val rect =
                character.rect

            val rawHeight =
                max(
                    rect.height,
                    documentHighlightHeight
                )

            val verticalPadding =
                max(
                    rawHeight *
                        HIGHLIGHT_VERTICAL_PADDING,
                    1.0
                )

            val centerY =
                (
                    rect.top +
                        rect.bottom
                    ) / 2.0

            val top =
                (
                    centerY -
                        rawHeight / 2.0 -
                        verticalPadding
                    ) * scaleY

            val bottom =
                (
                    centerY +
                        rawHeight / 2.0 +
                        verticalPadding
                    ) * scaleY

            val left =
                rect.left * scaleX

            val right =
                max(
                    rect.right * scaleX,
                        left + dp(2f).toDouble()
                )

            canvas.drawRect(
                left.toFloat(),
                top.toFloat(),
                right.toFloat(),
                bottom.toFloat(),
                selectionPaint
            )
        }
    }

    override fun onTouchEvent(
        event: MotionEvent
    ): Boolean {

        val currentBitmap =
            bitmap ?: return false

        val currentText =
            pageText ?: return false

        if (currentText.text.isEmpty()) {
            return false
        }

        scaleDetector.onTouchEvent(event)

        when (event.actionMasked) {

            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y

                selectionLongPressTriggered = false
                isSelecting = false

                cancelPendingSelection()

                handler.postDelayed(
                    longPressRunnable,
                    LONG_PRESS_MS
                )

                return true
            }

            MotionEvent.ACTION_MOVE -> {

                if (isZooming) {
                    cancelPendingSelection()
                    return true
                }

                if (selectionLongPressTriggered) {
                    val index =
                        characterAt(
                            event.x,
                            event.y
                        )

                    if (index >= 0) {
                        selectionEnd = index
                        invalidate()
                        dispatchSelection()
                    }

                    return true
                }

                /*
                 * Before the long press fires, do not claim the
                 * gesture from ScrollView. This allows ordinary
                 * one-finger document scrolling.
                 */
                return true
            }

            MotionEvent.ACTION_UP -> {
                cancelPendingSelection()

                if (selectionLongPressTriggered) {
                    val index =
                        characterAt(
                            event.x,
                            event.y
                        )

                    if (index >= 0) {
                        selectionEnd = index
                    }

                    invalidate()
                    dispatchSelection()

                    isSelecting = false

                    parent.requestDisallowInterceptTouchEvent(
                        false
                    )

                    performClick()

                    return true
                }

                parent.requestDisallowInterceptTouchEvent(
                    false
                )

                performClick()

                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelPendingSelection()

                isSelecting = false
                selectionLongPressTriggered = false

                parent.requestDisallowInterceptTouchEvent(
                    false
                )

                return true
            }
        }

        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun dispatchSelection() {
        val text =
            pageText ?: return

        if (
            selectionStart < 0 ||
            selectionEnd < 0
        ) {
            listener?.onSelectionCleared(this)
            return
        }

        try {
            val selection =
                selectionEngine.select(
                    pageText = text,
                    firstCharacterIndex =
                        selectionStart,
                    secondCharacterIndex =
                        selectionEnd
                )

            listener?.onSelectionChanged(
                this,
                selection
            )
        } catch (
            _: IllegalArgumentException
        ) {
            listener?.onSelectionCleared(this)
        }
    }

    private fun characterAt(
        viewX: Float,
        viewY: Float
    ): Int {

        val currentText =
            pageText ?: return -1

        val imageWidth =
            bitmapWidth()

        val imageHeight =
            bitmapHeight()

        if (
            imageWidth <= 0 ||
            imageHeight <= 0 ||
            width <= 0 ||
            height <= 0
        ) {
            return -1
        }

        val bitmapX =
            viewX *
                imageWidth.toFloat() /
                width.toFloat()

        val bitmapY =
            viewY *
                imageHeight.toFloat() /
                height.toFloat()

        var bestIndex = -1

        var bestDistance =
            Float.MAX_VALUE

        for (character in currentText.characters) {

            val rect =
                character.rect

            if (
                bitmapX >= rect.left &&
                bitmapX <= rect.right &&
                bitmapY >= rect.top &&
                bitmapY <= rect.bottom
            ) {
                return character.characterIndex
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

        return bestIndex
    }

    private fun cancelPendingSelection() {
        handler.removeCallbacks(
            longPressRunnable
        )
    }

    private fun bitmapWidth(): Int {
        return bitmap?.width ?: 0
    }

    private fun bitmapHeight(): Int {
        return bitmap?.height ?: 0
    }

    private fun dp(
        value: Float
    ): Int {
        return (
            value *
                resources.displayMetrics.density
            ).toInt()
    }
}
