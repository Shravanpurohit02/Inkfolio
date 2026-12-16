package com.smartnotes.documentworkspace.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/**
 * Custom view for search match indicators (dots showing match positions)
 */
class SearchMatchIndicator @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var matchCount = 0
    private var currentMatch = 0
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFF6B6B.toInt() // Coral for current
    }
    private val dotPaintInactive = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFB8B8FF.toInt() // Periwinkle for others
    }
    private val dotRadius = 4f
    private val dotSpacing = 12f

    fun setMatches(count: Int, current: Int = 0) {
        matchCount = count
        currentMatch = current
        invalidate()
    }

    fun setCurrentMatch(current: Int) {
        currentMatch = current
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (matchCount <= 1) return

        val startX = (width - (matchCount * dotSpacing)).toFloat() / 2
        val centerY = height / 2f

        for (i in 0 until matchCount) {
            val x = startX + i * dotSpacing + dotSpacing / 2
            val paint = if (i == currentMatch) dotPaint else dotPaintInactive
            canvas.drawCircle(x, centerY, dotRadius, paint)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // Ensure minimum height for dots
        val minHeight = (dotRadius * 2 + 4).toInt()
        if (measuredHeight < minHeight) {
            setMeasuredDimension(measuredWidth, minHeight)
        }
    }
}