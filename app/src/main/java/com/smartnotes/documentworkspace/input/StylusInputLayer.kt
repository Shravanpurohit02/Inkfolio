package com.smartnotes.documentworkspace.input

import android.view.MotionEvent
import com.smartnotes.core.model.InkTool

/**
 * Shared, view-independent stylus event policy for the PDF reader and workspace.
 * MotionEvent history is copied immediately because the platform may recycle the event.
 */
internal object StylusInputLayer {
    enum class PointerKind { STYLUS, ERASER, FINGER, OTHER }

    data class Sample(
        val x: Float,
        val y: Float,
        val pressure: Float,
        val timestampNanos: Long
    )

    fun pointerKind(event: MotionEvent, pointerIndex: Int): PointerKind {
        if (pointerIndex !in 0 until event.pointerCount) return PointerKind.OTHER
        return when (event.getToolType(pointerIndex)) {
            MotionEvent.TOOL_TYPE_STYLUS -> PointerKind.STYLUS
            MotionEvent.TOOL_TYPE_ERASER -> PointerKind.ERASER
            MotionEvent.TOOL_TYPE_FINGER -> PointerKind.FINGER
            else -> PointerKind.OTHER
        }
    }

    fun actionPointerKind(event: MotionEvent): PointerKind =
        pointerKind(event, event.actionIndex.coerceIn(0, (event.pointerCount - 1).coerceAtLeast(0)))

    fun stylusPointerIndex(event: MotionEvent): Int {
        for (index in 0 until event.pointerCount) {
            val kind = pointerKind(event, index)
            if (kind == PointerKind.STYLUS || kind == PointerKind.ERASER) return index
        }
        return -1
    }

    fun hasStylus(event: MotionEvent): Boolean = stylusPointerIndex(event) >= 0

    /** The hardware eraser overrides the selected drawing tool when it is exposed by Android. */
    fun effectiveTool(selected: InkTool, event: MotionEvent, pointerIndex: Int): InkTool =
        if (pointerKind(event, pointerIndex) == PointerKind.ERASER) InkTool.ERASER else selected

    fun samples(
        event: MotionEvent,
        pointerIndex: Int,
        mapX: (Float) -> Float,
        mapY: (Float) -> Float
    ): List<Sample> {
        if (pointerIndex !in 0 until event.pointerCount) return emptyList()
        val result = ArrayList<Sample>(event.historySize + 1)
        for (historyIndex in 0 until event.historySize) {
            result += Sample(
                x = mapX(event.getHistoricalX(pointerIndex, historyIndex)),
                y = mapY(event.getHistoricalY(pointerIndex, historyIndex)),
                pressure = event.getHistoricalPressure(pointerIndex, historyIndex).safePressure(),
                timestampNanos = event.getHistoricalEventTime(historyIndex) * 1_000_000L
            )
        }
        result += Sample(
            x = mapX(event.getX(pointerIndex)),
            y = mapY(event.getY(pointerIndex)),
            pressure = event.getPressure(pointerIndex).safePressure(),
            timestampNanos = event.eventTime * 1_000_000L
        )
        return result
    }

    private fun Float.safePressure(): Float =
        if (isFinite()) coerceIn(0f, 1f) else 0f
}
