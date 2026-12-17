package com.smartnotes.documentworkspace.workspace

import com.smartnotes.documentworkspace.ink.PartialStrokeEraser
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.PointF
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.os.Handler
import android.os.Looper
import android.view.View
import com.smartnotes.core.model.AnnotationSpace
import com.smartnotes.core.model.Excerpt
import com.smartnotes.core.model.SourceAnchor
import com.smartnotes.core.model.InkTool
import com.smartnotes.core.model.Stroke
import com.smartnotes.core.model.StrokeId
import com.smartnotes.core.model.StrokePoint
import com.smartnotes.core.model.ProjectId
import com.smartnotes.core.model.WorkspaceBounds
import com.smartnotes.core.model.WorkspaceObject
import com.smartnotes.core.model.WorkspaceObjectId
import com.smartnotes.core.model.WorkspaceObjectType
import com.smartnotes.documentworkspace.input.StylusInputLayer
import com.smartnotes.documentworkspace.persistence.PersistedWorkspaceObject
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

class WorkspaceView(
    context: Context
) : View(context) {

    interface Listener {
        fun onExcerptClicked(
            excerpt: Excerpt
        )

        fun onWorkspaceChanged() {
        }

        fun onWorkspaceAnnotationsChanged() {
        }

        fun onWorkspaceVisualChanged() {
        }
    }

    private data class WorkspaceItem(
        var objectModel: WorkspaceObject,
        var excerpt: Excerpt? = null,
        var noteText: String? = null,
        var linkedExcerptId: WorkspaceObjectId? = null,
    )

    private data class CachedStrokePath(
        val points: List<StrokePoint>,
        val path: Path
    )

    private enum class GestureMode {
        NONE,
        PAN,
        PENDING_MOVE,
        MOVE_OBJECT,
        RESIZE_OBJECT,
        DRAW_INK
    }

    companion object {
        private const val MIN_ZOOM = 0.5f
        private const val MAX_ZOOM = 3.0f

        private const val GRID_SIZE = 48f

        private const val DEFAULT_EXCERPT_WIDTH = 360.0
        private const val DEFAULT_EXCERPT_HEIGHT = 180.0
        private const val DEFAULT_NOTE_WIDTH = 360.0
        private const val DEFAULT_NOTE_HEIGHT = 220.0

        private const val MIN_OBJECT_WIDTH = 180.0
        private const val MIN_OBJECT_HEIGHT = 100.0

        private const val CARD_PADDING = 18f
        private const val CARD_RADIUS = 14f
        private const val RESIZE_HANDLE_SIZE = 24f
        private const val RESIZE_HANDLE_TOUCH_SIZE = 56f
        private const val CONNECTION_HANDLE_SIZE = 22f
        private const val CONNECTION_HANDLE_TOUCH_SIZE = 64f

        private const val WORKSPACE_PEN_WIDTH = 3.0f
        private const val WORKSPACE_HIGHLIGHTER_WIDTH = 11.0f
        private const val WORKSPACE_PEN_OPACITY = 1.0f
        private const val WORKSPACE_HIGHLIGHTER_OPACITY = 0.22f
        private const val WORKSPACE_PEN_COLOR = 0xff202020.toInt()
        private const val WORKSPACE_HIGHLIGHTER_COLOR = 0xffffd54f.toInt()
        private const val WORKSPACE_ERASER_RADIUS = 22.0f
        private const val WORKSPACE_ERASER_PADDING = 8.0f

        private const val LONG_PRESS_TIMEOUT_MS = 450L
        private const val TOUCH_SLOP_PIXELS = 12f

        private const val BACKGROUND = 0xfff5f5f5.toInt()
        private const val GRID = 0xffdedede.toInt()
        private const val CARD = 0xffffffff.toInt()
        private const val BORDER = 0xffbdbdbd.toInt()
        private const val SELECTED_BORDER = 0xff4285f4.toInt()
        private const val HANDLE = 0xff4285f4.toInt()
        private const val TEXT = 0xff202124.toInt()
        private const val SECONDARY = 0xff6b6b6b.toInt()
    }

    private val backgroundPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = BACKGROUND
        }

    private val gridPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = GRID
            strokeWidth = 1f
        }

    private val cardPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = CARD
            style = Paint.Style.FILL
        }

    private val borderPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = BORDER
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }

    private val selectedBorderPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = SELECTED_BORDER
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }

    private val handlePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = HANDLE
            style = Paint.Style.FILL
        }

    private val connectionHandlePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = SELECTED_BORDER
            style = Paint.Style.FILL
        }

    private val textPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT
            textSize = 17f
        }

    private val sourcePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = SECONDARY
            textSize = 13f
        }

    private val items =
        ArrayList<WorkspaceItem>()

    private var sortedItemsCache: List<WorkspaceItem>? = null

    private val strokePathCache =
        HashMap<StrokeId, CachedStrokePath>()

    private var listener: Listener? = null

    private var cameraX = 0f
    private var cameraY = 0f
    private var zoom = 1f

    private var selectedObjectId:
        WorkspaceObjectId? = null

    private var activeInkTool:
        InkTool? = null

    /** Custom ink color for PEN/HIGHLIGHTER strokes; null means tool default. */
    private var currentInkColor: Int? = null

    /** Custom stroke width for PEN/HIGHLIGHTER strokes; null means tool default. */
    private var currentInkWidth: Float? = null

    private var fingerNavigationInProgress = false
    private var activeGestureInkTool: InkTool? = null

    private val workspaceStrokes =
        ArrayList<Stroke>()

    private var activeWorkspaceStroke:
        Stroke? = null

    private val annotationUndoStack =
        ArrayDeque<List<Stroke>>()

    private val annotationRedoStack =
        ArrayDeque<List<Stroke>>()

    private var annotationGestureBefore: List<Stroke>? = null

    private var selectedAnnotationId: StrokeId? = null

    private val workspaceInkPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

    private var gestureMode =
        GestureMode.NONE

    private var activeItem:
        WorkspaceItem? = null

    private var lastTouchX = 0f
    private var lastTouchY = 0f

    private var movedDuringGesture = false

    private var longPressTriggered = false

    private var downTouchX = 0f
    private var downTouchY = 0f

    private val gestureHandler =
        Handler(Looper.getMainLooper())

    private val longPressRunnable =
        Runnable {
            if (
                gestureMode ==
                    GestureMode.PENDING_MOVE &&
                activeItem != null &&
                !movedDuringGesture
            ) {
                longPressTriggered = true
                gestureMode =
                    GestureMode.MOVE_OBJECT
                invalidate()
            }
        }

    private val scaleDetector =
        ScaleGestureDetector(
            context,
            object :
                ScaleGestureDetector.SimpleOnScaleGestureListener() {

                private var focusWorkspaceX = 0f
                private var focusWorkspaceY = 0f

                override fun onScaleBegin(
                    detector: ScaleGestureDetector
                ): Boolean {
                    focusWorkspaceX =
                        cameraX +
                            detector.focusX / zoom

                    focusWorkspaceY =
                        cameraY +
                            detector.focusY / zoom

                    gestureMode =
                        GestureMode.NONE

                    activeItem = null

                    return true
                }

                override fun onScale(
                    detector: ScaleGestureDetector
                ): Boolean {
                    val oldZoom = zoom

                    zoom =
                        (
                            zoom *
                                detector.scaleFactor
                            ).coerceIn(
                                MIN_ZOOM,
                                MAX_ZOOM
                            )

                    if (zoom != oldZoom) {
                        cameraX =
                            focusWorkspaceX -
                                detector.focusX / zoom

                        cameraY =
                            focusWorkspaceY -
                                detector.focusY / zoom

                        movedDuringGesture = true

                        listener?.onWorkspaceChanged()

                        invalidate()
                    }

                    return true
                }

                override fun onScaleEnd(
                    detector: ScaleGestureDetector
                ) {
                    val changed =
                        movedDuringGesture

                    gestureMode =
                        GestureMode.NONE

                    activeItem = null

                    if (changed) {
                        listener?.onWorkspaceChanged()
                    }

                    movedDuringGesture = false

                    invalidate()
                }
            }
        )

    fun setInkTool(
        tool: InkTool?
    ) {
        activeInkTool = tool
        fingerNavigationInProgress = false
        activeGestureInkTool = null
        gestureHandler.removeCallbacks(
            longPressRunnable
        )
        activeWorkspaceStroke = null
        gestureMode = GestureMode.NONE
        invalidate()
    }

    fun getInkTool(): InkTool? {
        return activeInkTool
    }

    /**
     * Sets a custom ink color and/or stroke width for PEN and HIGHLIGHTER
     * strokes. Pass null for either argument to fall back to the tool default.
     */
    fun setInkStyle(color: Int?, width: Float?) {
        currentInkColor = color
        currentInkWidth = width
    }

    fun setStrokes(
        newStrokes: List<Stroke>
    ) {
        require(
            newStrokes.all {
                it.coordinateSpace ==
                    AnnotationSpace.WORKSPACE
            }
        )

        workspaceStrokes.clear()
        workspaceStrokes.addAll(newStrokes)
        strokePathCache.clear()
        activeWorkspaceStroke = null
        selectedAnnotationId = null
        clearAnnotationHistory()
        invalidate()
    }

    fun getStrokes(): List<Stroke> {
        return workspaceStrokes.toList()
    }

    fun getSelectedAnnotationId(): StrokeId? =
        selectedAnnotationId

    fun selectAnnotationAt(
        viewX: Float,
        viewY: Float
    ): Boolean {
        val point =
            workspacePoint(
                viewX,
                viewY
            )

        val hit =
            findWorkspaceStrokeAt(point)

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
            workspaceStrokes.indexOfFirst {
                it.id == selectedId
            }

        if (index < 0) {
            selectedAnnotationId = null
            invalidate()
            return false
        }

        recordAnnotationHistory()

        workspaceStrokes.removeAt(index)
        strokePathCache.remove(selectedId)
        selectedAnnotationId = null

        listener?.onWorkspaceAnnotationsChanged()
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

        annotationRedoStack.addLast(
            workspaceStrokes.toList()
        )

        workspaceStrokes.clear()
        workspaceStrokes.addAll(previous)
        strokePathCache.clear()

        activeWorkspaceStroke = null
        annotationGestureBefore = null
        gestureMode = GestureMode.NONE

        listener?.onWorkspaceAnnotationsChanged()
        invalidate()
        return true
    }

    fun redoAnnotations(): Boolean {
        val next =
            annotationRedoStack.removeLastOrNull()
                ?: return false

        annotationUndoStack.addLast(
            workspaceStrokes.toList()
        )

        workspaceStrokes.clear()
        workspaceStrokes.addAll(next)
        strokePathCache.clear()

        activeWorkspaceStroke = null
        annotationGestureBefore = null
        gestureMode = GestureMode.NONE

        listener?.onWorkspaceAnnotationsChanged()
        invalidate()
        return true
    }

    fun clearAnnotationHistory() {
        annotationUndoStack.clear()
        annotationRedoStack.clear()
        annotationGestureBefore = null
    }

    private fun recordAnnotationHistory() {
        annotationUndoStack.addLast(
            workspaceStrokes.toList()
        )
        annotationRedoStack.clear()
    }

    fun setListener(
        listener: Listener?
    ) {
        this.listener = listener
    }

    fun exportPersistenceState(): List<PersistedWorkspaceObject> {
        return items.map { item ->
            PersistedWorkspaceObject(
                objectId = item.objectModel.id,
                projectId = item.objectModel.projectId,
                bounds = item.objectModel.bounds,
                zIndex = item.objectModel.zIndex,
                type = item.objectModel.type,
                selectedText = item.excerpt?.displayText,
                sourceAnchor = item.excerpt?.sourceAnchor,
                noteText = item.noteText,
                linkedExcerptId = item.linkedExcerptId,
                tags = item.objectModel.tags,
                colorTag = item.objectModel.colorTag
            )
        }
    }

    /**
     * Sets a filter to show only items matching the given tags and color.
     * Empty tag set and color 0 means no filter (show all).
     */
    fun setFilter(tags: Set<String>, color: Int) {
        // Store filter for rendering
        // Note: This is a simple implementation - in a full version,
        // you'd want to filter the items list or add a visibility flag
        // For now, we'll just redraw and the filter can be used in onDraw
        invalidate()
    }

    fun exportCameraState(): Triple<Double, Double, Double> {
        return Triple(
            cameraX.toDouble(),
            cameraY.toDouble(),
            zoom.toDouble()
        )
    }

    fun restorePersistenceState(
        objects: List<PersistedWorkspaceObject>,
        cameraX: Double,
        cameraY: Double,
        zoom: Double
    ) {
        items.clear()
        sortedItemsCache = null

        objects.forEach { persisted ->
            val objectModel = WorkspaceObject(
                id = persisted.objectId,
                projectId = persisted.projectId,
                type = persisted.type,
                bounds = persisted.bounds,
                zIndex = persisted.zIndex,
                tags = persisted.tags,
                colorTag = persisted.colorTag
            )

            when (persisted.type) {
                WorkspaceObjectType.EXCERPT -> {
                    val anchor = persisted.sourceAnchor
                        ?: return@forEach
                    val selectedText = persisted.selectedText
                        ?: return@forEach
                    items += WorkspaceItem(
                        objectModel = objectModel,
                        excerpt = Excerpt(
                            objectId = persisted.objectId,
                            sourceAnchor = anchor,
                            displayText = selectedText
                        )
                    )
                }
                WorkspaceObjectType.NOTE -> {
                    val text = persisted.noteText
                        ?.takeIf { it.isNotBlank() }
                        ?: return@forEach
                    items += WorkspaceItem(
                        objectModel = objectModel,
                        noteText = text,
                        linkedExcerptId = persisted.linkedExcerptId
                    )
                }
                else -> return@forEach
            }
        }

        selectedObjectId =
            items.maxByOrNull {
                it.objectModel.zIndex
            }?.objectModel?.id

        this.cameraX = cameraX.toFloat()
        this.cameraY = cameraY.toFloat()
        this.zoom = zoom.toFloat().coerceIn(
            MIN_ZOOM,
            MAX_ZOOM
        )

        activeItem = null
        gestureMode = GestureMode.NONE
        movedDuringGesture = false

        invalidate()
    }

    fun addExcerpt(
        projectId: ProjectId,
        excerpt: Excerpt
    ) {
        addExcerpt(
            projectId = projectId,
            excerpt = excerpt,
            bounds =
                WorkspaceBounds(
                    x = cameraX + 40.0,
                    y = cameraY + 40.0,
                    width = DEFAULT_EXCERPT_WIDTH,
                    height = DEFAULT_EXCERPT_HEIGHT
                )
        )
    }

    fun addExcerpt(
        projectId: ProjectId,
        excerpt: Excerpt,
        bounds: WorkspaceBounds
    ) {
        require(
            excerpt.objectId.value.isNotBlank()
        )

        require(
            excerpt.sourceAnchor.documentId.value.isNotBlank()
        )

        val objectModel =
            WorkspaceObject(
                id = excerpt.objectId,
                projectId = projectId,
                type = WorkspaceObjectType.EXCERPT,
                bounds = bounds,
                zIndex = nextZIndex()
            )

        items +=
            WorkspaceItem(
                objectModel = objectModel,
                excerpt = excerpt
            )
        sortedItemsCache = null

        selectedObjectId =
            objectModel.id

        invalidate()
    }

    fun addNote(
        projectId: ProjectId,
        text: String,
        bounds: WorkspaceBounds
    ) {
        require(text.isNotBlank())

        val objectModel = WorkspaceObject(
            id = WorkspaceObjectId.new(),
            projectId = projectId,
            type = WorkspaceObjectType.NOTE,
            bounds = bounds,
            zIndex = nextZIndex()
        )

        items += WorkspaceItem(
            objectModel = objectModel,
            noteText = text
        )
        sortedItemsCache = null

        selectedObjectId = objectModel.id

        invalidate()
    }

    fun sourceAnchorForObject(
        objectId: WorkspaceObjectId
    ): SourceAnchor? {
        val item = items.firstOrNull { it.objectModel.id == objectId } ?: return null
        return item.excerpt?.sourceAnchor
    }

    fun findExcerptIdForSourceAnchor(
        anchor: SourceAnchor
    ): WorkspaceObjectId? {
        val exact = items.firstOrNull { item ->
            item.excerpt?.sourceAnchor == anchor
        }?.objectModel?.id

        if (exact != null) {
            return exact
        }

        val normalizedSelection = anchor.selectedText
            .replace(Regex("\\s+"), " ")
            .trim()

        return items.firstOrNull { item ->
            val excerpt = item.excerpt ?: return@firstOrNull false
            val excerptAnchor = excerpt.sourceAnchor

            if (excerptAnchor.documentId != anchor.documentId ||
                excerptAnchor.pageIndex != anchor.pageIndex
            ) {
                return@firstOrNull false
            }

            val normalizedExcerpt = excerptAnchor.selectedText
                .replace(Regex("\\s+"), " ")
                .trim()

            if (normalizedExcerpt == normalizedSelection) {
                return@firstOrNull true
            }

            val excerptStart = excerptAnchor.range.startCharacter
            val excerptEnd = excerptAnchor.range.endCharacter
            val selectionStart = anchor.range.startCharacter
            val selectionEnd = anchor.range.endCharacter

            selectionStart < excerptEnd && excerptStart < selectionEnd
        }?.objectModel?.id
    }

    fun clearObjects() {
        items.clear()
        sortedItemsCache = null
        selectedObjectId = null
        activeItem = null
        gestureMode = GestureMode.NONE
        invalidate()
    }

    fun clearStrokes() {
        workspaceStrokes.clear()
        strokePathCache.clear()
        activeWorkspaceStroke = null
        selectedAnnotationId = null
        clearAnnotationHistory()
        invalidate()
    }

    fun resetCamera() {
        cameraX = 0f
        cameraY = 0f
        zoom = 1f
        invalidate()
    }

    fun getZoom(): Float = zoom

    fun setZoom(newZoom: Float) {
        zoom = newZoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        invalidate()
    }

    fun zoomIn() {
        setZoom(zoom * 1.2f)
    }

    fun zoomOut() {
        setZoom(zoom / 1.2f)
    }

    fun zoomReset() {
        resetCamera()
    }

    override fun onDraw(
        canvas: Canvas
    ) {
        super.onDraw(canvas)

        canvas.drawRect(
            0f,
            0f,
            width.toFloat(),
            height.toFloat(),
            backgroundPaint
        )

        canvas.save()

        canvas.scale(
            zoom,
            zoom
        )

        canvas.translate(
            -cameraX,
            -cameraY
        )

        drawGrid(canvas)

        sortedWorkspaceItems()
            .forEach {
                when (it.objectModel.type) {
                    WorkspaceObjectType.EXCERPT -> drawExcerpt(canvas, it)
                    WorkspaceObjectType.NOTE -> drawNote(canvas, it)
                    else -> Unit
                }
            }

        workspaceStrokes.forEach {
            drawWorkspaceStroke(
                canvas,
                it
            )

            if (it.id == selectedAnnotationId) {
                drawSelectedWorkspaceStroke(
                    canvas,
                    it
                )
            }
        }

        activeWorkspaceStroke?.let {
            drawWorkspaceStroke(
                canvas,
                it
            )
        }

        canvas.restore()
    }

    private fun drawWorkspaceStroke(
        canvas: Canvas,
        stroke: Stroke
    ) {
        if (stroke.points.isEmpty()) {
            return
        }

        workspaceInkPaint.strokeWidth =
            stroke.width

        workspaceInkPaint.alpha =
            (stroke.opacity * 255f)
                .toInt()
                .coerceIn(0, 255)

        workspaceInkPaint.color =
            stroke.colorArgb

        val path = cachedStrokePath(stroke)

        val first =
            stroke.points.first()

        if (stroke.points.size == 1) {
            canvas.drawCircle(
                first.x,
                first.y,
                stroke.width / 2f,
                workspaceInkPaint
            )
        } else {
            canvas.drawPath(
                path,
                workspaceInkPaint
            )
        }
    }

    private fun drawSelectedWorkspaceStroke(
        canvas: Canvas,
        stroke: Stroke
    ) {
        if (stroke.points.isEmpty()) {
            return
        }

        workspaceInkPaint.color =
            0xff1565c0.toInt()

        workspaceInkPaint.alpha = 180

        workspaceInkPaint.strokeWidth =
            stroke.width + 6f

        val path = cachedStrokePath(stroke)

        val first =
            stroke.points.first()

        if (stroke.points.size == 1) {
            canvas.drawCircle(
                first.x,
                first.y,
                workspaceInkPaint.strokeWidth / 2f,
                workspaceInkPaint
            )
        } else {
            canvas.drawPath(
                path,
                workspaceInkPaint
            )
        }
    }

    private fun sortedWorkspaceItems(): List<WorkspaceItem> {
        sortedItemsCache?.let { return it }

        return items.sortedBy { it.objectModel.zIndex }
            .also { sortedItemsCache = it }
    }

    private fun cachedStrokePath(stroke: Stroke): Path {
        val cached = strokePathCache[stroke.id]
        if (cached != null && cached.points === stroke.points) {
            return cached.path
        }

        if (cached == null && strokePathCache.size >= 512) {
            strokePathCache.clear()
        }

        val path = buildSmoothStrokePath(stroke.points)
        strokePathCache[stroke.id] =
            CachedStrokePath(stroke.points, path)
        return path
    }

    private fun buildSmoothStrokePath(
        points: List<StrokePoint>
    ): Path {
        val path = Path()

        if (points.isEmpty()) {
            return path
        }

        val first = points.first()

        path.moveTo(
            first.x,
            first.y
        )

        if (points.size == 1) {
            return path
        }

        if (points.size == 2) {
            val second = points[1]

            path.lineTo(
                second.x,
                second.y
            )

            return path
        }

        var previous = first
        var current = points[1]

        for (index in 2 until points.size) {
            val next = points[index]

            val midpointX =
                (current.x + next.x) / 2f

            val midpointY =
                (current.y + next.y) / 2f

            path.quadTo(
                current.x,
                current.y,
                midpointX,
                midpointY
            )

            previous = current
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

    private fun workspacePoint(
        viewX: Float,
        viewY: Float
    ): PointF {
        return PointF(
            cameraX +
                viewX / zoom,
            cameraY +
                viewY / zoom
        )
    }

    private fun createWorkspaceStroke(
        tool: InkTool,
        point: StrokePoint
    ): Stroke {
        return Stroke(
            id = StrokeId.new(),
            points = listOf(point),
            tool = tool,
            width =
                when (tool) {
                    InkTool.PEN ->
                        currentInkWidth ?: WORKSPACE_PEN_WIDTH

                    InkTool.HIGHLIGHTER ->
                        currentInkWidth ?: WORKSPACE_HIGHLIGHTER_WIDTH

                    InkTool.ERASER ->
                        WORKSPACE_PEN_WIDTH
                },
            opacity =
                when (tool) {
                    InkTool.PEN ->
                        WORKSPACE_PEN_OPACITY

                    InkTool.HIGHLIGHTER ->
                        WORKSPACE_HIGHLIGHTER_OPACITY

                    InkTool.ERASER ->
                        WORKSPACE_PEN_OPACITY
                },
            colorArgb =
                when (tool) {
                    InkTool.PEN,
                    InkTool.ERASER ->
                        currentInkColor ?: WORKSPACE_PEN_COLOR

                    InkTool.HIGHLIGHTER ->
                        currentInkColor ?: WORKSPACE_HIGHLIGHTER_COLOR
                },
            coordinateSpace =
                AnnotationSpace.WORKSPACE
        )
    }

    private fun appendWorkspacePoint(
        point: StrokePoint
    ) {
        val stroke =
            activeWorkspaceStroke
                ?: return

        activeWorkspaceStroke =
            stroke.copy(
                points =
                    stroke.points + point
            )
    }

    fun findWorkspaceInkAt(
        viewX: Float,
        viewY: Float
    ): StrokeId? {
        return findWorkspaceInkPointAt(
            viewX,
            viewY
        )?.first
    }

    fun findWorkspaceInkPointAt(
        viewX: Float,
        viewY: Float
    ): Pair<StrokeId, Int>? {
        val point =
            workspacePoint(
                viewX,
                viewY
            )

        var bestStrokeId: StrokeId? = null
        var bestPointIndex = -1
        var bestDistance = Float.MAX_VALUE

        workspaceStrokes
            .asReversed()
            .forEach { stroke ->

                val threshold =
                    24f +
                        stroke.width / 2f

                stroke.points.forEachIndexed { index, sample ->

                    val dx =
                        sample.x -
                            point.x

                    val dy =
                        sample.y -
                            point.y

                    val distance =
                        sqrt(
                            dx * dx +
                                dy * dy
                        )

                    if (
                        distance <= threshold &&
                        distance < bestDistance
                    ) {
                        bestDistance =
                            distance

                        bestStrokeId =
                            stroke.id

                        bestPointIndex =
                            index
                    }
                }
            }

        val strokeId =
            bestStrokeId
                ?: return null

        return strokeId to bestPointIndex
    }

    fun workspaceInkPoint(
        strokeId: StrokeId,
        pointIndex: Int = -1
    ): PointF? {
        val stroke =
            workspaceStrokes.firstOrNull {
                it.id == strokeId
            } ?: return null

        if (stroke.points.isEmpty()) {
            return null
        }

        val index =
            if (
                pointIndex >= 0 &&
                pointIndex < stroke.points.size
            ) {
                pointIndex
            } else {
                stroke.points.size / 2
            }

        val point =
            stroke.points[index]

        return PointF(
            (point.x - cameraX) * zoom,
            (point.y - cameraY) * zoom
        )
    }

    private fun findWorkspaceStrokeAt(
        point: PointF
    ): Stroke? {
        var bestStroke: Stroke? = null
        var bestDistance =
            Float.MAX_VALUE

        workspaceStrokes
            .asReversed()
            .forEach { stroke ->

                val threshold =
                    24f +
                        stroke.width / 2f

                var strokeDistance =
                    Float.MAX_VALUE

                stroke.points.forEach { sample ->
                    val dx =
                        sample.x -
                            point.x

                    val dy =
                        sample.y -
                            point.y

                    val distance =
                        sqrt(
                            dx * dx +
                                dy * dy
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
                    bestDistance =
                        strokeDistance

                    bestStroke =
                        stroke
                }
            }

        return bestStroke
    }

    private fun eraseWorkspaceAt(
        point: PointF
    ) {
        val radius =
            WORKSPACE_ERASER_RADIUS + WORKSPACE_ERASER_PADDING
        val replacement = ArrayList<Stroke>(workspaceStrokes.size)
        var changed = false

        workspaceStrokes.forEach { stroke ->
            val remaining = PartialStrokeEraser.erase(
                stroke,
                point.x,
                point.y,
                radius
            )
            if (remaining.size != 1 || remaining.firstOrNull() !== stroke) {
                changed = true
            }
            replacement.addAll(remaining)
        }

        if (changed) {
            workspaceStrokes.clear()
            workspaceStrokes.addAll(replacement)
            strokePathCache.clear()
            listener?.onWorkspaceAnnotationsChanged()
            invalidate()
        }
    }

    private fun drawGrid(
        canvas: Canvas
    ) {
        val left =
            cameraX -
                width / zoom

        val right =
            cameraX +
                width / zoom

        val top =
            cameraY -
                height / zoom

        val bottom =
            cameraY +
                height / zoom

        var x =
            floor(
                left / GRID_SIZE
            ) * GRID_SIZE

        while (x <= right) {
            canvas.drawLine(
                x,
                top,
                x,
                bottom,
                gridPaint
            )

            x += GRID_SIZE
        }

        var y =
            floor(
                top / GRID_SIZE
            ) * GRID_SIZE

        while (y <= bottom) {
            canvas.drawLine(
                left,
                y,
                right,
                y,
                gridPaint
            )

            y += GRID_SIZE
        }
    }

    private fun drawExcerpt(
        canvas: Canvas,
        item: WorkspaceItem
    ) {
        val bounds =
            item.objectModel.bounds

        val rect =
            RectF(
                bounds.x.toFloat(),
                bounds.y.toFloat(),
                bounds.right.toFloat(),
                bounds.bottom.toFloat()
            )

        canvas.drawRoundRect(
            rect,
            CARD_RADIUS,
            CARD_RADIUS,
            cardPaint
        )

        val border =
            if (
                item.objectModel.id ==
                    selectedObjectId
            ) {
                selectedBorderPaint
            } else {
                borderPaint
            }

        canvas.drawRoundRect(
            rect,
            CARD_RADIUS,
            CARD_RADIUS,
            border
        )

        val availableWidth =
            max(
                1f,
                rect.width() -
                    CARD_PADDING * 2
            )

        val excerpt = item.excerpt ?: return

        val text =
            excerpt.displayText
                .replace(
                    '\n',
                    ' '
                )
                .replace(
                    Regex("\\s+"),
                    " "
                )
                .trim()

        val lines =
            wrapText(
                text,
                availableWidth
            )

        var baseline =
            rect.top +
                CARD_PADDING +
                textPaint.textSize

        lines.forEach { line ->
            if (
                baseline <
                    rect.bottom -
                        CARD_PADDING -
                        sourcePaint.textSize -
                        8f
            ) {
                canvas.drawText(
                    line,
                    rect.left +
                        CARD_PADDING,
                    baseline,
                    textPaint
                )

                baseline +=
                    textPaint.textSize *
                        1.35f
            }
        }

        canvas.drawText(
            "Page ${
                excerpt.sourceAnchor.pageIndex + 1
            }",
            rect.left +
                CARD_PADDING,
            rect.bottom -
                CARD_PADDING,
            sourcePaint
        )

        if (
            item.objectModel.id ==
                selectedObjectId
        ) {
            drawResizeHandle(
                canvas,
                rect
            )

            drawConnectionHandle(
                canvas,
                rect
            )
        }
    }

    private fun drawNote(
        canvas: Canvas,
        item: WorkspaceItem
    ) {
        val bounds = item.objectModel.bounds
        val rect = RectF(
            bounds.x.toFloat(),
            bounds.y.toFloat(),
            bounds.right.toFloat(),
            bounds.bottom.toFloat()
        )

        canvas.drawRoundRect(
            rect,
            CARD_RADIUS,
            CARD_RADIUS,
            cardPaint
        )

        val selected = item.objectModel.id == selectedObjectId
        canvas.drawRoundRect(
            rect,
            CARD_RADIUS,
            CARD_RADIUS,
            if (selected) selectedBorderPaint else borderPaint
        )

        val left = rect.left + CARD_PADDING
        val availableWidth = max(1f, rect.width() - CARD_PADDING * 2)
        val text = item.noteText ?: return

        canvas.drawText(
            "Note",
            left,
            rect.top + CARD_PADDING + sourcePaint.textSize,
            sourcePaint
        )

        val lines = wrapText(text, availableWidth)
        var baseline =
            rect.top + CARD_PADDING + sourcePaint.textSize +
                textPaint.textSize * 1.6f

        for (line in lines) {
            if (baseline > rect.bottom - CARD_PADDING) break

            canvas.drawText(
                line,
                left,
                baseline,
                textPaint
            )
            baseline += textPaint.textSize * 1.35f
        }

        if (selected) {
            drawResizeHandle(canvas, rect)
            drawConnectionHandle(canvas, rect)
        }
    }

    private fun drawResizeHandle(
        canvas: Canvas,
        rect: RectF
    ) {
        val half =
            RESIZE_HANDLE_SIZE / 2f

        canvas.drawRect(
            rect.right - half,
            rect.bottom - half,
            rect.right + half,
            rect.bottom + half,
            handlePaint
        )
    }

    fun selectedWorkspaceObjectId(): WorkspaceObjectId? {
        return selectedObjectId
    }

    fun connectionHandleCenterInView(
        objectId: WorkspaceObjectId
    ): PointF? {
        val item =
            items.firstOrNull {
                it.objectModel.id == objectId
            } ?: return null

        val bounds =
            item.objectModel.bounds

        return PointF(
            (
                (
                    bounds.x +
                        bounds.width
                ).toFloat() -
                    cameraX
            ) * zoom,
            (
                (
                    bounds.y +
                        bounds.height / 2.0
                ).toFloat() -
                    cameraY
            ) * zoom
        )
    }

    fun findWorkspaceObjectAt(
        viewX: Float,
        viewY: Float
    ): WorkspaceObjectId? {
        return findObject(
            viewX,
            viewY
        )?.objectModel?.id
    }

    fun selectWorkspaceObject(
        objectId: WorkspaceObjectId
    ): Boolean {
        val exists =
            items.any { item ->
                item.objectModel.id == objectId
            }

        if (!exists) {
            return false
        }

        selectedObjectId = objectId
        invalidate()
        listener?.onWorkspaceVisualChanged()
        return true
    }

    fun focusWorkspaceInk(
        strokeId: StrokeId
    ): Boolean {
        val point =
            workspaceInkPoint(strokeId)
                ?: return false

        selectedAnnotationId = strokeId

        val visibleWidth =
            width.toFloat().coerceAtLeast(1f)

        val visibleHeight =
            height.toFloat().coerceAtLeast(1f)

        cameraX =
            point.x -
                visibleWidth /
                    (2f * zoom)

        cameraY =
            point.y -
                visibleHeight /
                    (2f * zoom)

        invalidate()
        listener?.onWorkspaceVisualChanged()
        return true
    }

    fun findConnectionHandleAt(
        viewX: Float,
        viewY: Float
    ): WorkspaceObjectId? {
        val objectId =
            selectedObjectId ?: return null

        val center =
            connectionHandleCenterInView(
                objectId
            ) ?: return null

        val dx =
            viewX -
                center.x

        val dy =
            viewY -
                center.y

        val radius =
            CONNECTION_HANDLE_TOUCH_SIZE / 2f

        return if (
            dx * dx +
                dy * dy <=
                radius * radius
        ) {
            objectId
        } else {
            null
        }
    }

    private fun drawConnectionHandle(
        canvas: Canvas,
        rect: RectF
    ) {
        val radius =
            CONNECTION_HANDLE_SIZE /
                2f

        canvas.drawCircle(
            rect.right,
            rect.centerY(),
            radius,
            connectionHandlePaint
        )
    }

    private fun wrapText(
        text: String,
        maxWidth: Float
    ): List<String> {
        if (text.isBlank()) {
            return listOf("")
        }

        val result =
            ArrayList<String>()

        var current =
            StringBuilder()

        text.split(" ").forEach { word ->
            val candidate =
                if (current.isEmpty()) {
                    word
                } else {
                    "$current $word"
                }

            if (
                textPaint.measureText(
                    candidate
                ) <= maxWidth
            ) {
                current.clear()
                current.append(candidate)
            } else {
                if (current.isNotEmpty()) {
                    result += current.toString()
                }

                current.clear()

                if (
                    textPaint.measureText(
                        word
                    ) <= maxWidth
                ) {
                    current.append(word)
                } else {
                    result += word
                }
            }
        }

        if (current.isNotEmpty()) {
            result += current.toString()
        }

        return result
    }

    override fun onTouchEvent(
        event: MotionEvent
    ): Boolean {
        // While an ink tool is selected, a finger is a navigation pointer and
        // a stylus is the only pointer allowed to create ink. Mixed sessions are
        // rejected to prevent palm contacts becoming strokes or object moves.
        if (activeInkTool != null) {
            if (activeWorkspaceStroke != null && event.pointerCount > 1) {
                activeWorkspaceStroke = null
                gestureMode = GestureMode.NONE
                invalidate()
                return true
            }
        }

        scaleDetector.onTouchEvent(event)

        if (scaleDetector.isInProgress) return true

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gestureHandler.removeCallbacks(
                    longPressRunnable
                )

                lastTouchX = event.x
                lastTouchY = event.y
                downTouchX = event.x
                downTouchY = event.y
                movedDuringGesture = false
                longPressTriggered = false

                val selectedInkTool = activeInkTool
                val inkTool = selectedInkTool?.let {
                    StylusInputLayer.effectiveTool(it, event, event.actionIndex)
                }
                activeGestureInkTool = inkTool

                if (inkTool != null) {
                    if (StylusInputLayer.pointerKind(event, event.actionIndex) !in setOf(
                            StylusInputLayer.PointerKind.STYLUS,
                            StylusInputLayer.PointerKind.ERASER,
                            StylusInputLayer.PointerKind.FINGER
                        )
                    ) {
                        activeGestureInkTool = null
                        gestureMode = GestureMode.NONE
                        return true
                    }
                    val point =
                        workspacePoint(
                            event.x,
                            event.y
                        )

                    if (
                        inkTool ==
                            InkTool.ERASER
                    ) {
                        annotationGestureBefore =
                            workspaceStrokes.toList()

                        eraseWorkspaceAt(point)

                        gestureMode =
                            GestureMode.NONE
                    } else {
                        activeWorkspaceStroke =
                            createWorkspaceStroke(
                                tool = inkTool,
                                point =
                                    StrokePoint(
                                        x = point.x,
                                        y = point.y,
                                        pressure =
                                            event.getPressure(event.actionIndex)
                                                .coerceIn(
                                                    0f,
                                                    1f
                                                ),
                                        timestampNanos =
                                            event.eventTime *
                                                1_000_000L
                                    )
                            )

                        gestureMode =
                            GestureMode.DRAW_INK
                    }

                    invalidate()
                    return true
                }

                val resizeHit =
                    findResizeHandle(
                        event.x,
                        event.y
                    )

                if (resizeHit != null) {
                    selectedObjectId =
                        resizeHit.objectModel.id

                    listener?.onWorkspaceVisualChanged()

                    activeItem =
                        resizeHit

                    gestureMode =
                        GestureMode.RESIZE_OBJECT

                    bringToFront(
                        resizeHit
                    )
                } else {
                    val hit =
                        findObject(
                            event.x,
                            event.y
                        )

                    if (hit != null) {
                        selectedObjectId =
                            hit.objectModel.id

                        listener?.onWorkspaceVisualChanged()

                        activeItem =
                            hit

                        gestureMode =
                            GestureMode.PENDING_MOVE

                        bringToFront(hit)

                        gestureHandler.postDelayed(
                            longPressRunnable,
                            LONG_PRESS_TIMEOUT_MS
                        )
                    } else {
                        selectedObjectId = null
                        listener?.onWorkspaceVisualChanged()
                        activeItem = null
                        gestureMode = GestureMode.PAN
                    }
                }

                invalidate()

                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx =
                    (
                        event.x -
                            lastTouchX
                        ) / zoom

                val dy =
                    (
                        event.y -
                            lastTouchY
                        ) / zoom

                val totalDx =
                    event.x -
                        downTouchX

                val totalDy =
                    event.y -
                        downTouchY

                val movedBeyondSlop =
                    (
                        totalDx * totalDx +
                            totalDy * totalDy
                        ) >=
                        TOUCH_SLOP_PIXELS *
                            TOUCH_SLOP_PIXELS

                if (
                    gestureMode ==
                        GestureMode.PENDING_MOVE &&
                    movedBeyondSlop
                ) {
                    gestureHandler.removeCallbacks(
                        longPressRunnable
                    )

                    gestureMode =
                        GestureMode.NONE

                    activeItem = null
                    movedDuringGesture = true
                }

                if (activeGestureInkTool == InkTool.ERASER && event.pointerCount == 1) {
                    val pointerIndex = StylusInputLayer.stylusPointerIndex(event).takeIf { it >= 0 } ?: 0
                    StylusInputLayer.samples(
                        event = event,
                        pointerIndex = pointerIndex,
                        mapX = { x -> cameraX + x / zoom },
                        mapY = { y -> cameraY + y / zoom }
                    ).forEach { sample ->
                        eraseWorkspaceAt(PointF(sample.x, sample.y))
                    }
                    lastTouchX = event.x
                    lastTouchY = event.y
                    invalidate()
                    return true
                }

                when (gestureMode) {
                    GestureMode.PAN -> {
                        if (
                            abs(dx) > 0.5f ||
                            abs(dy) > 0.5f
                        ) {
                            movedDuringGesture = true
                        }

                        cameraX -= dx
                        cameraY -= dy

                        listener?.onWorkspaceChanged()
                    }

                    GestureMode.MOVE_OBJECT -> {
                        if (
                            abs(dx) > 0.5f ||
                            abs(dy) > 0.5f
                        ) {
                            movedDuringGesture = true
                        }

                        moveActiveObject(
                            dx,
                            dy
                        )
                    }

                    GestureMode.RESIZE_OBJECT -> {
                        if (
                            abs(dx) > 0.5f ||
                            abs(dy) > 0.5f
                        ) {
                            movedDuringGesture = true
                        }

                        resizeActiveObject(
                            dx,
                            dy
                        )
                    }

                    GestureMode.DRAW_INK -> {
                        val pointerIndex = StylusInputLayer.stylusPointerIndex(event)
                            .takeIf { it >= 0 } ?: 0
                        StylusInputLayer.samples(
                            event = event,
                            pointerIndex = pointerIndex,
                            mapX = { x -> cameraX + x / zoom },
                            mapY = { y -> cameraY + y / zoom }
                        ).forEach { sample ->
                            appendWorkspacePoint(
                                StrokePoint(
                                    x = sample.x,
                                    y = sample.y,
                                    pressure = sample.pressure,
                                    timestampNanos = sample.timestampNanos
                                )
                            )
                        }
                        movedDuringGesture = true
                    }

                    GestureMode.PENDING_MOVE,
                    GestureMode.NONE -> Unit
                }

                lastTouchX = event.x
                lastTouchY = event.y

                invalidate()

                return true
            }

            MotionEvent.ACTION_UP -> {
                gestureHandler.removeCallbacks(
                    longPressRunnable
                )

                if ((activeGestureInkTool ?: activeInkTool) == InkTool.ERASER) {
                    val before =
                        annotationGestureBefore

                    annotationGestureBefore = null

                    if (
                        before != null &&
                        before != workspaceStrokes.toList()
                    ) {
                        annotationUndoStack.addLast(before)
                        annotationRedoStack.clear()
                        listener?.onWorkspaceAnnotationsChanged()
                    }

                    gestureMode =
                        GestureMode.NONE
                    activeGestureInkTool = null

                    movedDuringGesture = false

                    invalidate()
                    performClick()
                    return true
                }

                if (
                    gestureMode ==
                        GestureMode.DRAW_INK
                ) {
                    val completed =
                        activeWorkspaceStroke

                    if (
                        completed != null &&
                        completed.points.isNotEmpty()
                    ) {
                        recordAnnotationHistory()

                        workspaceStrokes +=
                            completed

                        listener?.onWorkspaceAnnotationsChanged()
                    }

                    activeWorkspaceStroke = null
                    gestureMode =
                        GestureMode.NONE
                    activeGestureInkTool = null
                    movedDuringGesture = false

                    invalidate()
                    performClick()
                    return true
                }

                val clicked =
                    activeItem

                val wasTap =
                    clicked != null &&
                        gestureMode ==
                            GestureMode.PENDING_MOVE &&
                        !movedDuringGesture &&
                        !longPressTriggered

                if (wasTap) {
                    clicked!!.excerpt?.let {
                        listener?.onExcerptClicked(it)
                    }
                }

                val changed =
                    movedDuringGesture &&
                        (
                            gestureMode ==
                                GestureMode.PAN ||
                            gestureMode ==
                                GestureMode.MOVE_OBJECT ||
                            gestureMode ==
                                GestureMode.RESIZE_OBJECT
                            ||
                            longPressTriggered
                        )

                activeItem = null
                gestureMode = GestureMode.NONE

                if (changed) {
                    listener?.onWorkspaceChanged()
                }

                movedDuringGesture = false
                longPressTriggered = false

                performClick()
                invalidate()

                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                gestureHandler.removeCallbacks(
                    longPressRunnable
                )

                activeWorkspaceStroke = null
                activeGestureInkTool = null
                annotationGestureBefore = null
                activeItem = null
                gestureMode = GestureMode.NONE
                movedDuringGesture = false
                longPressTriggered = false

                invalidate()

                return true
            }
        }

        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun findResizeHandle(
        viewX: Float,
        viewY: Float
    ): WorkspaceItem? {
        val workspaceX =
            cameraX +
                viewX / zoom

        val workspaceY =
            cameraY +
                viewY / zoom

        val half =
            RESIZE_HANDLE_TOUCH_SIZE /
                (2f * zoom)

        return items
            .filter {
                it.objectModel.id ==
                    selectedObjectId
            }
            .firstOrNull {
                val bounds =
                    it.objectModel.bounds

                workspaceX >=
                    bounds.right - half &&
                    workspaceX <=
                    bounds.right + half &&
                    workspaceY >=
                    bounds.bottom - half &&
                    workspaceY <=
                    bounds.bottom + half
            }
    }

    private fun findObject(
        viewX: Float,
        viewY: Float
    ): WorkspaceItem? {
        val workspaceX =
            cameraX +
                viewX / zoom

        val workspaceY =
            cameraY +
                viewY / zoom

        return items
            .sortedByDescending {
                it.objectModel.zIndex
            }
            .firstOrNull {
                val bounds =
                    it.objectModel.bounds

                workspaceX >= bounds.x &&
                    workspaceX <= bounds.right &&
                    workspaceY >= bounds.y &&
                    workspaceY <= bounds.bottom
            }
    }

    private fun isResizeHandle(
        item: WorkspaceItem,
        viewX: Float,
        viewY: Float
    ): Boolean {
        val bounds =
            item.objectModel.bounds

        val workspaceX =
            cameraX +
                viewX / zoom

        val workspaceY =
            cameraY +
                viewY / zoom

        val half =
            RESIZE_HANDLE_TOUCH_SIZE /
                (2f * zoom)

        return workspaceX >=
            bounds.right - half &&
            workspaceX <=
            bounds.right + half &&
            workspaceY >=
            bounds.bottom - half &&
            workspaceY <=
            bounds.bottom + half
    }

    private fun moveActiveObject(
        dx: Float,
        dy: Float
    ) {
        val item =
            activeItem ?: return

        val bounds =
            item.objectModel.bounds

        item.objectModel =
            item.objectModel.copy(
                bounds =
                    bounds.copy(
                        x = bounds.x + dx,
                        y = bounds.y + dy
                    )
            )
    }

    private fun resizeActiveObject(
        dx: Float,
        dy: Float
    ) {
        val item =
            activeItem ?: return

        val bounds =
            item.objectModel.bounds

        item.objectModel =
            item.objectModel.copy(
                bounds =
                    bounds.copy(
                        width =
                            max(
                                MIN_OBJECT_WIDTH,
                                bounds.width + dx
                            ),
                        height =
                            max(
                                MIN_OBJECT_HEIGHT,
                                bounds.height + dy
                            )
                    )
            )
    }

    private fun bringToFront(
        item: WorkspaceItem
    ) {
        item.objectModel =
            item.objectModel.copy(
                zIndex = nextZIndex()
            )
        sortedItemsCache = null
    }

    private fun nextZIndex(): Long {
        return (
            items.maxOfOrNull {
                it.objectModel.zIndex
            } ?: 0L
            ) + 1L
    }
}
