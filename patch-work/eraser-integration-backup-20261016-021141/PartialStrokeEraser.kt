package com.smartnotes.documentworkspace.ink

import com.smartnotes.core.model.Stroke
import com.smartnotes.core.model.StrokeId
import com.smartnotes.core.model.StrokePoint
import kotlin.math.max

/** Removes only the sampled portion touched by the eraser, preserving untouched runs. */
internal object PartialStrokeEraser {
    fun erase(stroke: Stroke, x: Float, y: Float, radius: Float): List<Stroke> {
        if (stroke.points.isEmpty() || radius <= 0f) return listOf(stroke)
        val radiusSquared = radius * radius
        val points = stroke.points
        val touched = BooleanArray(points.size) { index ->
            val point = points[index]
            val hitRadius = radius + stroke.width * point.pressure.coerceIn(0f, 1f) / 2f
            val dx = point.x - x
            val dy = point.y - y
            dx * dx + dy * dy <= hitRadius * hitRadius
        }
        if (touched.none { it }) return listOf(stroke)

        // A segment crossing the eraser is also removed even when neither endpoint
        // falls inside the circle. This avoids leaving long, thin bridges in sparse ink.
        for (index in 0 until points.lastIndex) {
            if (segmentDistanceSquared(x, y, points[index], points[index + 1]) <= radiusSquared) {
                touched[index] = true
                touched[index + 1] = true
            }
        }

        val runs = ArrayList<List<StrokePoint>>()
        var run = ArrayList<StrokePoint>()
        points.forEachIndexed { index, point ->
            if (touched[index]) {
                if (run.isNotEmpty()) { runs += run; run = ArrayList() }
            } else {
                run += point
            }
        }
        if (run.isNotEmpty()) runs += run
        return runs.filter { it.isNotEmpty() }.map { remaining ->
            stroke.copy(id = StrokeId.new(), points = remaining.toList())
        }
    }

    private fun segmentDistanceSquared(x: Float, y: Float, a: StrokePoint, b: StrokePoint): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val lengthSquared = dx * dx + dy * dy
        if (lengthSquared <= 0f) {
            val px = x - a.x; val py = y - a.y
            return px * px + py * py
        }
        val t = (((x - a.x) * dx + (y - a.y) * dy) / lengthSquared).coerceIn(0f, 1f)
        val px = a.x + t * dx; val py = a.y + t * dy
        val ex = x - px; val ey = y - py
        return ex * ex + ey * ey
    }
}
