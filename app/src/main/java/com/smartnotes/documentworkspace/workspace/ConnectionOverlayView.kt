package com.smartnotes.documentworkspace.workspace

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.smartnotes.core.model.WorkspaceConnection
import com.smartnotes.core.model.WorkspaceConnectionEndpoint
import com.smartnotes.core.model.WorkspaceObjectId
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

class ConnectionOverlayView(
    context: Context
) : View(context) {

    companion object {
        private const val LINK_MARKER_HIT_RADIUS = 24f
    }

    interface Listener {
        fun findConnectionEndpointAt(
            x: Float,
            y: Float
        ): WorkspaceConnectionEndpoint?

        fun connectionEndpointPoint(
            endpoint: WorkspaceConnectionEndpoint
        ): PointF?

        fun isLinkMode(): Boolean

        fun onLinkEndpointTapped(
            endpoint: WorkspaceConnectionEndpoint
        ): Boolean

        fun onConnectionClicked(
            connection: WorkspaceConnection
        )

        fun selectedWorkspaceObjectId():
            WorkspaceObjectId?
    }

    private var listener: Listener? = null

    private val connections =
        ArrayList<WorkspaceConnection>()

    private var activeEndpoint: WorkspaceConnectionEndpoint? = null
    private var activeTargetEndpoint: WorkspaceConnectionEndpoint? = null
    private var activeConnection: WorkspaceConnection? = null
    private var selectedConnection: WorkspaceConnection? = null

    private var previewX = 0f
    private var previewY = 0f

    private val connectionPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = 0xff3949ab.toInt()
            alpha = 220
        }

    private val selectedConnectionPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 6f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = 0xff3949ab.toInt()
            alpha = 255
        }

    private val previewPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = 0xff3949ab.toInt()
            alpha = 235
        }

    private val selectedEndpointPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
            color = 0xff3949ab.toInt()
            alpha = 240
        }

    private val linkMarkerFillPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
            alpha = 250
        }

    private val linkMarkerStrokePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = 0xff3949ab.toInt()
            alpha = 245
        }

    private val linkGlyphPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.4f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = 0xff3949ab.toInt()
            alpha = 255
        }

    private val endpointPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xff3949ab.toInt()
            alpha = 235
        }

    fun setListener(listener: Listener?) {
        this.listener = listener
    }

    fun setConnections(
        newConnections: List<WorkspaceConnection>
    ) {
        connections.clear()
        connections.addAll(newConnections)

        if (
            selectedConnection != null &&
            connections.none {
                it.id == selectedConnection?.id
            }
        ) {
            selectedConnection = null
        }

        invalidate()
    }

    fun setSelectedConnection(
        connection: WorkspaceConnection?
    ) {
        selectedConnection = connection
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val currentListener =
            listener ?: return

        // Persisted connections are global relationships.
        // They are therefore rendered independently of selection.
        connections.forEach { connection ->
            val start =
                currentListener.connectionEndpointPoint(
                    connection.from
                )

            val end =
                currentListener.connectionEndpointPoint(
                    connection.to
                )

            val selected =
                selectedConnection?.id == connection.id

            /*
             * Endpoint positions are resolved on every draw from the
             * live PDF/workspace coordinate systems. Nothing is cached
             * in screen coordinates.
             *
             * Draw the connector first. Endpoint icons are deliberately
             * drawn afterwards so the line can never visually detach
             * from or cover the endpoint icon.
             */
            if (
                start != null &&
                end != null &&
                isPointVisible(start) &&
                isPointVisible(end)
            ) {
                val paint =
                    if (selected) {
                        selectedConnectionPaint
                    } else {
                        connectionPaint
                    }

                drawConnection(
                    canvas,
                    start,
                    end,
                    paint
                )
            }

            /*
             * Each endpoint owns its own permanent marker.
             *
             * This is intentionally independent of the connector line:
             * if the other endpoint is outside the current viewport,
             * the visible endpoint remains discoverable.
             */
            if (start != null) {
                drawLinkMarker(
                    canvas,
                    start,
                    selected = selected
                )
            }

            if (end != null) {
                drawLinkMarker(
                    canvas,
                    end,
                    selected = selected
                )
            }
        }

        // Active Link-mode endpoint and live connector.
        val endpoint =
            activeEndpoint

        if (endpoint != null) {
            val start =
                currentListener.connectionEndpointPoint(
                    endpoint
                )

            if (start != null) {
                // Selected source endpoint.
                canvas.drawCircle(
                    start.x,
                    start.y,
                    13f,
                    selectedEndpointPaint
                )

                canvas.drawCircle(
                    start.x,
                    start.y,
                    5f,
                    selectedEndpointPaint
                )

                if (currentListener.isLinkMode()) {
                    val targetPoint =
                        activeTargetEndpoint?.let {
                            currentListener.connectionEndpointPoint(
                                it
                            )
                        }

                    val endPoint =
                        targetPoint
                            ?: PointF(
                                previewX,
                                previewY
                            )

                    drawConnection(
                        canvas,
                        start,
                        endPoint,
                        previewPaint
                    )

                    canvas.drawCircle(
                        endPoint.x,
                        endPoint.y,
                        6f,
                        selectedEndpointPaint
                    )
                }
            }
        }
    }

    private fun isPointVisible(
        point: PointF
    ): Boolean {
        return point.x >= 0f &&
            point.x <= width.toFloat() &&
            point.y >= 0f &&
            point.y <= height.toFloat()
    }

    private fun drawConnection(
        canvas: Canvas,
        start: PointF,
        end: PointF,
        paint: Paint
    ) {
        canvas.drawLine(
            start.x,
            start.y,
            end.x,
            end.y,
            paint
        )
    }

    private fun drawLinkMarker(
        canvas: Canvas,
        center: PointF,
        selected: Boolean
    ) {
        val radius =
            if (selected) {
                15f
            } else {
                13f
            }

        if (selected) {
            canvas.drawCircle(
                center.x,
                center.y,
                20f,
                selectedEndpointPaint
            )
        }

        // White backing keeps the marker readable over PDF/ink.
        canvas.drawCircle(
            center.x,
            center.y,
            radius,
            linkMarkerFillPaint
        )

        canvas.drawCircle(
            center.x,
            center.y,
            radius,
            linkMarkerStrokePaint
        )

        canvas.save()

        canvas.rotate(
            -45f,
            center.x,
            center.y
        )

        val left =
            RectF(
                center.x - 9f,
                center.y - 3.5f,
                center.x + 1f,
                center.y + 3.5f
            )

        val right =
            RectF(
                center.x - 1f,
                center.y - 3.5f,
                center.x + 9f,
                center.y + 3.5f
            )

        canvas.drawRoundRect(
            left,
            3.5f,
            3.5f,
            linkGlyphPaint
        )

        canvas.drawRoundRect(
            right,
            3.5f,
            3.5f,
            linkGlyphPaint
        )

        canvas.drawLine(
            center.x - 3f,
            center.y,
            center.x + 3f,
            center.y,
            linkGlyphPaint
        )

        canvas.restore()
    }

    fun setLinkMode(
        enabled: Boolean
    ) {
        if (!enabled) {
            activeEndpoint = null
            activeTargetEndpoint = null
        }

        if (enabled) {
            activeConnection = null
            activeTargetEndpoint = null
        }

        invalidate()
    }

    override fun onTouchEvent(
        event: MotionEvent
    ): Boolean {
        val currentListener =
            listener ?: return false

        if (currentListener.isLinkMode()) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activeConnection = null

                    val endpoint =
                        currentListener.findConnectionEndpointAt(
                            event.x,
                            event.y
                        )

                    if (endpoint == null) {
                        return false
                    }

                    val keepSelected =
                        currentListener.onLinkEndpointTapped(
                            endpoint
                        )

                    if (!keepSelected) {
                        activeEndpoint = null
                        invalidate()
                        return true
                    }

                    activeEndpoint = endpoint
                    activeTargetEndpoint = null
                    previewX = event.x
                    previewY = event.y

                    parent?.requestDisallowInterceptTouchEvent(
                        true
                    )

                    invalidate()
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (activeEndpoint != null) {
                        val target =
                            currentListener.findConnectionEndpointAt(
                                event.x,
                                event.y
                            )

                        if (
                            target != null &&
                            target != activeEndpoint
                        ) {
                            activeTargetEndpoint = target

                            val targetPoint =
                                currentListener.connectionEndpointPoint(
                                    target
                                )

                            if (targetPoint != null) {
                                previewX = targetPoint.x
                                previewY = targetPoint.y
                            } else {
                                activeTargetEndpoint = null
                                previewX = event.x
                                previewY = event.y
                            }
                        } else {
                            activeTargetEndpoint = null
                            previewX = event.x
                            previewY = event.y
                        }

                        invalidate()
                    }

                    return true
                }

                MotionEvent.ACTION_UP -> {
                    val source =
                        activeEndpoint

                    if (source != null) {
                        val target =
                            activeTargetEndpoint
                                ?: currentListener.findConnectionEndpointAt(
                                    event.x,
                                    event.y
                                )

                        if (
                            target != null &&
                            target != source
                        ) {
                            currentListener.onLinkEndpointTapped(
                                target
                            )
                        }

                        activeEndpoint = null
                        activeTargetEndpoint = null
                    }

                    parent?.requestDisallowInterceptTouchEvent(
                        false
                    )

                    invalidate()
                    return true
                }

                MotionEvent.ACTION_CANCEL -> {
                    activeEndpoint = null
                    activeTargetEndpoint = null

                    parent?.requestDisallowInterceptTouchEvent(
                        false
                    )

                    invalidate()
                    return true
                }
            }

            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val endpointConnection =
                    findConnectionEndpointAt(
                        event.x,
                        event.y,
                        currentListener
                    )

                val connection =
                    endpointConnection
                        ?: findConnectionAt(
                            event.x,
                            event.y,
                            currentListener
                        )

                if (connection != null) {
                    activeConnection = connection

                    parent?.requestDisallowInterceptTouchEvent(
                        true
                    )

                    return true
                }

                return false
            }

            MotionEvent.ACTION_UP -> {
                val connection =
                    activeConnection

                if (connection != null) {
                    currentListener.onConnectionClicked(
                        connection
                    )

                    activeConnection = null

                    parent?.requestDisallowInterceptTouchEvent(
                        false
                    )

                    performClick()

                    return true
                }

                return false
            }

            MotionEvent.ACTION_CANCEL -> {
                activeEndpoint = null
                activeConnection = null

                parent?.requestDisallowInterceptTouchEvent(
                    false
                )

                invalidate()

                return true
            }
        }

        return false
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun findConnectionEndpointAt(
        x: Float,
        y: Float,
        currentListener: Listener
    ): WorkspaceConnection? {
        var bestConnection: WorkspaceConnection? = null
        var bestDistance = Float.MAX_VALUE

        connections.forEach { connection ->
            val start =
                currentListener.connectionEndpointPoint(
                    connection.from
                )

            if (start != null) {
                val distance =
                    distance(
                        x,
                        y,
                        start.x,
                        start.y
                    )

                if (
                    distance <= LINK_MARKER_HIT_RADIUS &&
                    distance < bestDistance
                ) {
                    bestConnection = connection
                    bestDistance = distance
                }
            }

            val end =
                currentListener.connectionEndpointPoint(
                    connection.to
                )

            if (end != null) {
                val distance =
                    distance(
                        x,
                        y,
                        end.x,
                        end.y
                    )

                if (
                    distance <= LINK_MARKER_HIT_RADIUS &&
                    distance < bestDistance
                ) {
                    bestConnection = connection
                    bestDistance = distance
                }
            }
        }

        return bestConnection
    }

    private fun distance(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float
    ): Float {
        val dx = x2 - x1
        val dy = y2 - y1
        return sqrt(
            dx * dx +
                dy * dy
        )
    }

    private fun findConnectionAt(
        x: Float,
        y: Float,
        currentListener: Listener
    ): WorkspaceConnection? {
        var bestConnection: WorkspaceConnection? = null
        var bestDistance = Float.MAX_VALUE

        connections.forEach { connection ->
            val start =
                currentListener.connectionEndpointPoint(
                    connection.from
                ) ?: return@forEach

            val end =
                currentListener.connectionEndpointPoint(
                    connection.to
                ) ?: return@forEach

            val distance =
                distanceToSegment(
                    x,
                    y,
                    start,
                    end
                )

            if (
                distance <= 24f &&
                distance < bestDistance
            ) {
                bestConnection = connection
                bestDistance = distance
            }
        }

        return bestConnection
    }

    private fun distanceToSegment(
        x: Float,
        y: Float,
        start: PointF,
        end: PointF
    ): Float {
        return distanceToSegment(
            x,
            y,
            start.x,
            start.y,
            end.x,
            end.y
        )
    }

    private fun distanceToSegment(
        px: Float,
        py: Float,
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float
    ): Float {
        val dx = bx - ax
        val dy = by - ay

        if (dx == 0f && dy == 0f) {
            val ex = px - ax
            val ey = py - ay

            return sqrt(
                ex * ex +
                    ey * ey
            )
        }

        val lengthSquared =
            dx * dx + dy * dy

        val projection =
            (
                (px - ax) * dx +
                    (py - ay) * dy
                ) / lengthSquared

        val t =
            projection.coerceIn(
                0f,
                1f
            )

        val closestX =
            ax + t * dx

        val closestY =
            ay + t * dy

        val ex =
            px - closestX

        val ey =
            py - closestY

        return sqrt(
            ex * ex +
                ey * ey
        )
    }
}
