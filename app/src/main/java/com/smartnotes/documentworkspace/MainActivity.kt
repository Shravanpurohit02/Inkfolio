package com.smartnotes.documentworkspace

import android.content.res.ColorStateList
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.PopupWindow
import com.smartnotes.core.model.AnnotationSpace
import com.smartnotes.core.model.ConnectionId
import com.smartnotes.core.model.ConnectionType
import com.smartnotes.core.model.DocumentId
import com.smartnotes.core.model.Excerpt
import com.smartnotes.core.model.InkTool
import com.smartnotes.core.model.ProjectId
import com.smartnotes.core.model.Stroke
import com.smartnotes.core.model.StrokeId
import com.smartnotes.core.model.StrokePoint
import com.smartnotes.core.model.WorkspaceConnection
import com.smartnotes.core.model.WorkspaceConnectionEndpoint
import com.smartnotes.core.model.WorkspaceObjectId
import com.smartnotes.core.model.WorkspaceNote
import com.smartnotes.document.api.DocumentHandle
import com.smartnotes.document.api.DocumentSource
import com.smartnotes.document.api.RenderViewport
import com.smartnotes.document.pdf.PdfDocumentEngine
import com.smartnotes.document.selection.SelectionResult
import com.smartnotes.documentworkspace.reader.DocumentViewport
import com.smartnotes.documentworkspace.persistence.PersistedWorkspaceState
import com.smartnotes.documentworkspace.persistence.PersistedDocumentStroke
import com.smartnotes.documentworkspace.persistence.PersistedWorkspaceConnection
import com.smartnotes.documentworkspace.persistence.PersistedWorkspaceStroke
import com.smartnotes.documentworkspace.persistence.WorkspacePersistence
import com.smartnotes.documentworkspace.workspace.ConnectionOverlayView
import com.smartnotes.documentworkspace.workspace.SourceAnchorFactory
import com.smartnotes.documentworkspace.workspace.WorkspaceView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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

    private var selectedConnection: WorkspaceConnection? = null

    private lateinit var statusText: TextView
    private lateinit var openButton: Button
    private lateinit var addExcerptButton: Button
    private lateinit var addNoteButton: Button
    private lateinit var selectToolButton: Button
    private lateinit var penToolButton: Button
    private lateinit var highlightToolButton: Button
    private lateinit var eraserToolButton: Button
    private lateinit var undoButton: Button
    private lateinit var redoButton: Button
    private lateinit var linkToolButton: Button
    private lateinit var deleteLinkButton: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var documentViewport: DocumentViewport
    private lateinit var workspaceView: WorkspaceView
    private lateinit var connectionOverlay: ConnectionOverlayView

    private val documentEngine by lazy {
        PdfDocumentEngine(applicationContext)
    }

    private var documentHandle: DocumentHandle? = null

    private var documentRenderJob: Job? = null

    private var loadedPageCount: Int = 0

    private var linkMode = false
    private var linkStartEndpoint: WorkspaceConnectionEndpoint? = null

    private var renderedPageIndex: Int = -1

    private val pageTexts =
        ArrayList<com.smartnotes.core.model.PageText>()

    private var currentProjectId:
        ProjectId? = null

    private var currentDocumentId:
        DocumentId? = null

    private var currentSelection:
        SelectionResult? = null

    private enum class AnnotationHistorySurface {
        DOCUMENT,
        WORKSPACE
    }

    private var lastAnnotationHistorySurface:
        AnnotationHistorySurface? = null

    private val workspacePersistence by lazy {
        WorkspacePersistence(applicationContext)
    }

    private val workspaceConnections =
        ArrayList<WorkspaceConnection>()

    private var currentSourceUri:
        String? = null

    private var currentDisplayName:
        String? = null

    override fun onCreate(
        savedInstanceState: Bundle?
    ) {
        super.onCreate(
            savedInstanceState
        )

        buildReaderUi()

        val persistedState =
            workspacePersistence.load()

        if (persistedState != null) {
            try {
                loadPdf(
                    uri = Uri.parse(
                        persistedState.sourceUri
                    ),
                    restoreState = persistedState
                )
            } catch (error: Throwable) {
                android.util.Log.e(
                    "DocumentWorkspace",
                    "PERSISTED_WORKSPACE_RESTORE_START_FAILED",
                    error
                )

                workspacePersistence.clear()

                statusText.text =
                    "Saved workspace could not be restored."
            }
        }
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

        toolbar.addView(title)
        toolbar.addView(openButton)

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

        addExcerptButton =
            Button(this).apply {
                text =
                    "ADD TO WORKSPACE"

                isEnabled = false

                setOnClickListener {
                    createExcerptFromSelection()
                }
            }

        addNoteButton =
            Button(this).apply {
                text = "NOTE"
                isEnabled = false
                setOnClickListener {
                    showToolPalette(
                        this,
                        "Notes",
                        listOf(
                            "Add note" to {
                                createWorkspaceNote()
                            },
                            "Add excerpt" to {
                                addExcerptButton.performClick()
                            }
                        )
                    )
                }
            }

        linkToolButton =
            Button(this).apply {
                text = ""
                contentDescription = "Create link"
                setOnClickListener {
                    showToolPalette(
                        this,
                        "Connections",
                        buildList {
                            add(
                                "Create connection" to {
                                    setLinkMode(true)
                                }
                            )

                            if (selectedConnection != null) {
                                add(
                                    "Delete selected connection" to {
                                        deleteSelectedConnection()
                                    }
                                )
                            }
                        }
                    )
                }
            }

        deleteLinkButton =
            Button(this).apply {
                text = ""
                contentDescription = "Delete selected link"
                visibility = View.GONE

                setCompoundDrawablesWithIntrinsicBounds(
                    R.drawable.ic_delete,
                    0,
                    0,
                    0
                )

                setOnClickListener {
                    deleteSelectedConnection()
                }
            }

        progressBar =
            ProgressBar(this).apply {
                visibility =
                    ProgressBar.GONE
            }

        documentViewport =
            DocumentViewport(this)

        selectToolButton =
            Button(this).apply {
                text = "SELECT"
                setOnClickListener {
                                        setLinkMode(false)
documentViewport.setInkTool(null)
                    workspaceView.setInkTool(null)
                    updateAnnotationToolButtons()
                }
            }

        penToolButton =
            Button(this).apply {
                text = "PEN"
                setOnClickListener {
                                        setLinkMode(false)
documentViewport.setInkTool(InkTool.PEN)
                    workspaceView.setInkTool(InkTool.PEN)
                    updateAnnotationToolButtons()
                }
            }

        highlightToolButton =
            Button(this).apply {
                text = "HIGHLIGHT"
                setOnClickListener {
                                        setLinkMode(false)
documentViewport.setInkTool(InkTool.HIGHLIGHTER)
                    workspaceView.setInkTool(InkTool.HIGHLIGHTER)
                    updateAnnotationToolButtons()
                }
            }

        eraserToolButton =
            Button(this).apply {
                text = "ERASER"
                setOnClickListener {
                                        setLinkMode(false)
documentViewport.setInkTool(InkTool.ERASER)
                    workspaceView.setInkTool(InkTool.ERASER)
                    updateAnnotationToolButtons()
                }
            }

        undoButton =
            Button(this).apply {
                text = "UNDO"
                isEnabled = false
                setOnClickListener {
                    when (lastAnnotationHistorySurface) {
                        AnnotationHistorySurface.DOCUMENT ->
                            documentViewport.undoAnnotations()

                        AnnotationHistorySurface.WORKSPACE ->
                            workspaceView.undoAnnotations()

                        null ->
                            false
                    }

                    updateAnnotationHistoryButtons()
                    updateAnnotationToolButtons()
                }
            }

        redoButton =
            Button(this).apply {
                text = "REDO"
                isEnabled = false
                setOnClickListener {
                    when (lastAnnotationHistorySurface) {
                        AnnotationHistorySurface.DOCUMENT ->
                            documentViewport.redoAnnotations()

                        AnnotationHistorySurface.WORKSPACE ->
                            workspaceView.redoAnnotations()

                        null ->
                            false
                    }

                    updateAnnotationHistoryButtons()
                    updateAnnotationToolButtons()
                }
            }

        workspaceView =
            WorkspaceView(this)

        connectionOverlay =
            ConnectionOverlayView(this)

        documentViewport.setListener(
            object :
                DocumentViewport.Listener {

                override fun onSelectionChanged(
                    selection: SelectionResult
                ) {
                    currentSelection =
                        selection

                    addExcerptButton.isEnabled =
                        currentDocumentId != null
                    addNoteButton.isEnabled =
                        currentProjectId != null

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
                    currentSelection =
                        null

                    addExcerptButton.isEnabled =
                        false
                    addNoteButton.isEnabled =
                        currentProjectId != null
                }

                override fun onAnnotationsChanged() {
                    lastAnnotationHistorySurface =
                        AnnotationHistorySurface.DOCUMENT

                    saveWorkspaceState()
                    updateAnnotationHistoryButtons()
                }

                override fun onViewportChanged() {
                    connectionOverlay.invalidate()
                }
            }
        )

        workspaceView.setListener(
            object :
                WorkspaceView.Listener {

                override fun onExcerptClicked(
                    excerpt: Excerpt
                ) {
                    focusExcerptSource(
                        excerpt
                    )
                }

                override fun onNoteClicked(
                    note: WorkspaceNote
                ) {
                    editWorkspaceNote(note)
                }

                override fun onWorkspaceChanged() {
                    connectionOverlay.invalidate()
                    saveWorkspaceState()
                }

                override fun onWorkspaceAnnotationsChanged() {
                    lastAnnotationHistorySurface =
                        AnnotationHistorySurface.WORKSPACE

                    connectionOverlay.invalidate()
                    saveWorkspaceState()
                    updateAnnotationHistoryButtons()
                }

                override fun onWorkspaceVisualChanged() {
                    connectionOverlay.invalidate()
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

        styleToolbarIcon(
            addExcerptButton,
            R.drawable.ic_excerpt,
            "Add excerpt to workspace"
        )

        styleToolbarIcon(
            addNoteButton,
            R.drawable.ic_note,
            "Add note"
        )

        styleToolbarIcon(
            selectToolButton,
            R.drawable.ic_select,
            "Select"
        )

        styleToolbarIcon(
            penToolButton,
            R.drawable.ic_pen,
            "Pen"
        )

        styleToolbarIcon(
            highlightToolButton,
            R.drawable.ic_highlight,
            "Highlighter"
        )

        styleToolbarIcon(
            eraserToolButton,
            R.drawable.ic_eraser,
            "Eraser"
        )

        styleToolbarIcon(
            undoButton,
            R.drawable.ic_undo,
            "Undo"
        )

        styleToolbarIcon(
            redoButton,
            R.drawable.ic_redo,
            "Redo"
        )

        styleToolbarIcon(
            linkToolButton,
            R.drawable.ic_link,
            "Create link"
        )
        styleToolbarIcon(
            deleteLinkButton,
            R.drawable.ic_delete,
            "Delete selected link"
        )

        val actionRow =
            LinearLayout(this).apply {
                orientation =
                    LinearLayout.HORIZONTAL

                gravity =
                    Gravity.CENTER

                setPadding(
                    dp(8),
                    dp(5),
                    dp(8),
                    dp(5)
                )

                background =
                    android.graphics.drawable.GradientDrawable().apply {
                        shape =
                            android.graphics.drawable.GradientDrawable.RECTANGLE
                        cornerRadius = dp(28).toFloat()
                        setColor(
                            Color.argb(
                                245,
                                250,
                                250,
                                250
                            )
                        )
                        setStroke(
                            dp(1),
                            Color.rgb(
                                224,
                                224,
                                224
                            )
                        )
                    }

                elevation =
                    dp(8).toFloat()

                addView(
                    addExcerptButton,
                    LinearLayout.LayoutParams(
                        dp(44),
                        dp(44)
                    )
                )

                addView(
                    addNoteButton,
                    LinearLayout.LayoutParams(
                        dp(44),
                        dp(44)
                    )
                )

                addView(
                    selectToolButton,
                    LinearLayout.LayoutParams(
                        dp(44),
                        dp(44)
                    )
                )

                addView(
                    penToolButton,
                    LinearLayout.LayoutParams(
                        dp(44),
                        dp(44)
                    )
                )

                addView(
                    highlightToolButton,
                    LinearLayout.LayoutParams(
                        dp(44),
                        dp(44)
                    )
                )

                addView(
                    eraserToolButton,
                    LinearLayout.LayoutParams(
                        dp(44),
                        dp(44)
                    )
                )

                addView(
                    undoButton,
                    LinearLayout.LayoutParams(
                        dp(44),
                        dp(44)
                    )
                )

                addView(
                    redoButton,
                    LinearLayout.LayoutParams(
                        dp(44),
                        dp(44)
                    )
                )

                addView(
                    linkToolButton,
                    LinearLayout.LayoutParams(
                        dp(44),
                        dp(44)
                    )
                )

                addView(
                    deleteLinkButton,
                    LinearLayout.LayoutParams(
                        dp(44),
                        dp(44)
                    )
                )
            }

        connectionOverlay.setListener(
            object :
                ConnectionOverlayView.Listener {

                override fun connectionEndpointPoint(
                    endpoint: WorkspaceConnectionEndpoint
                ): PointF? {
                    return when (endpoint) {
                        is WorkspaceConnectionEndpoint.DocumentSource -> {
                            val point =
                                documentViewport.sourceAnchorCenterInView(
                                    endpoint.sourceAnchor
                                ) ?: return null

                            pointInView(
                                documentViewport,
                                connectionOverlay,
                                point.x,
                                point.y
                            )
                        }

                        is WorkspaceConnectionEndpoint.WorkspaceObject -> {
                            val point =
                                workspaceView.connectionHandleCenterInView(
                                    endpoint.objectId
                                ) ?: return null

                            pointInView(
                                workspaceView,
                                connectionOverlay,
                                point.x,
                                point.y
                            )
                        }

                        is WorkspaceConnectionEndpoint.WorkspaceInk -> {
                            val point =
                                workspaceView.workspaceInkPoint(
                                    strokeId =
                                        endpoint.strokeId,
                                    pointIndex =
                                        endpoint.pointIndex
                                ) ?: return null

                            pointInView(
                                workspaceView,
                                connectionOverlay,
                                point.x,
                                point.y
                            )
                        }
                    }
                }

                override fun findConnectionEndpointAt(
                    x: Float,
                    y: Float
                ): WorkspaceConnectionEndpoint? {
                    val workspacePoint =
                        pointInView(
                            connectionOverlay,
                            workspaceView,
                            x,
                            y
                        )

                    workspaceView.findWorkspaceObjectAt(
                        workspacePoint.x,
                        workspacePoint.y
                    )?.let { objectId ->
                        return WorkspaceConnectionEndpoint.WorkspaceObject(
                            objectId = objectId
                        )
                    }

                    workspaceView.findWorkspaceInkPointAt(
                        workspacePoint.x,
                        workspacePoint.y
                    )?.let { hit ->
                        return WorkspaceConnectionEndpoint.WorkspaceInk(
                            strokeId =
                                hit.first,
                            pointIndex =
                                hit.second
                        )
                    }

                    val documentPoint =
                        pointInView(
                            connectionOverlay,
                            documentViewport,
                            x,
                            y
                        )

                    val documentId =
                        currentDocumentId

                    if (documentId != null) {
                        val sourceAnchor =
                            documentViewport.sourceAnchorAt(
                                documentId = documentId,
                                viewX = documentPoint.x,
                                viewY = documentPoint.y
                            )

                        if (sourceAnchor != null) {
                            val anchorPoint =
                                documentViewport.sourceAnchorCenterInView(
                                    sourceAnchor
                                )

                            if (anchorPoint != null) {
                                val dx =
                                    documentPoint.x -
                                        anchorPoint.x

                                val dy =
                                    documentPoint.y -
                                        anchorPoint.y

                                val radius =
                                    dp(36).toFloat()

                                if (
                                    dx * dx +
                                        dy * dy <=
                                        radius * radius
                                ) {
                                    return WorkspaceConnectionEndpoint.DocumentSource(
                                        documentId = documentId,
                                        sourceAnchor = sourceAnchor
                                    )
                                }
                            }
                        }
                    }

                    return null
                }

                override fun isLinkMode(): Boolean {
                    return linkMode
                }

                override fun onLinkEndpointTapped(
                    endpoint: WorkspaceConnectionEndpoint
                ): Boolean {
                    return handleLinkEndpointTap(endpoint)
                }

                override fun onConnectionClicked(
                    connection: WorkspaceConnection
                ) {
                    selectConnection(
                        connection
                    )

                    focusConnectionSource(
                        connection
                    )
                }

                override fun selectedWorkspaceObjectId():
                    WorkspaceObjectId? {
                    return workspaceView.selectedWorkspaceObjectId()
                }
            }
        )

        root.addView(
            actionRow,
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

        val isLandscape =
            resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE

        val workspaceLabel =
            TextView(this).apply {
                text =
                    "WORKSPACE"

                textSize =
                    13f

                setTextColor(
                    Color.DKGRAY
                )

                setPadding(
                    dp(12),
                    dp(6),
                    dp(12),
                    dp(6)
                )
            }

        val workspacePane =
            LinearLayout(this).apply {
                orientation =
                    LinearLayout.VERTICAL
            }

        workspacePane.addView(
            workspaceLabel,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        workspacePane.addView(
            workspaceView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        val readerWorkspaceContainer =
            LinearLayout(this).apply {
                orientation =
                    if (isLandscape) {
                        LinearLayout.HORIZONTAL
                    } else {
                        LinearLayout.VERTICAL
                    }
            }

        if (isLandscape) {
            readerWorkspaceContainer.addView(
                documentViewport,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0.60f
                )
            )

            readerWorkspaceContainer.addView(
                workspacePane,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0.40f
                )
            )
        } else {
            readerWorkspaceContainer.addView(
                documentViewport,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    0.60f
                )
            )

            readerWorkspaceContainer.addView(
                workspacePane,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    0.40f
                )
            )
        }

        val readerWorkspaceFrame =
            FrameLayout(this)

        readerWorkspaceFrame.addView(
            readerWorkspaceContainer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        readerWorkspaceFrame.addView(
            connectionOverlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        root.addView(
            readerWorkspaceFrame,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        setContentView(root)
    }

    private fun pointInView(
        from: View,
        to: View,
        x: Float,
        y: Float
    ): PointF {
        val fromLocation = IntArray(2)
        val toLocation = IntArray(2)

        from.getLocationOnScreen(fromLocation)
        to.getLocationOnScreen(toLocation)

        return PointF(
            x +
                fromLocation[0] -
                toLocation[0],
            y +
                fromLocation[1] -
                toLocation[1]
        )
    }

    private fun selectConnection(
        connection: WorkspaceConnection
    ) {
        selectedConnection = connection

        connectionOverlay.setSelectedConnection(
            connection
        )

        deleteLinkButton.visibility =
            View.VISIBLE

        statusText.text =
            "Link selected."
    }

    private fun deleteSelectedConnection() {
        val connection =
            selectedConnection ?: return

        val removed =
            workspaceConnections.removeAll {
                it.id == connection.id
            }

        if (!removed) {
            return
        }

        selectedConnection = null
        deleteLinkButton.visibility = View.GONE

        connectionOverlay.setSelectedConnection(
            null
        )

        connectionOverlay.setConnections(
            workspaceConnections
        )

        saveWorkspaceState()

        statusText.text =
            "Link deleted."
    }

    private fun setLinkMode(
        enabled: Boolean
    ) {
        linkMode = enabled

        if (!enabled) {
            linkStartEndpoint = null
        }

        connectionOverlay.setLinkMode(enabled)
        updateAnnotationToolButtons()

        if (enabled) {
            selectedConnection = null

            connectionOverlay.setSelectedConnection(
                null
            )

            deleteLinkButton.visibility =
                View.GONE

            documentViewport.setInkTool(null)
            workspaceView.setInkTool(null)
            updateAnnotationToolButtons()
            statusText.text =
                "Link mode: drag from one endpoint to another."
        } else {
            statusText.text =
                if (currentDocumentId == null) {
                    "No PDF opened"
                } else {
                    "Link mode off"
                }
        }
    }

    private fun handleLinkEndpointTap(
        endpoint: WorkspaceConnectionEndpoint
    ): Boolean {
        val first =
            linkStartEndpoint

        if (first == null) {
            linkStartEndpoint = endpoint
            statusText.text =
                "Source selected. Drag to the target endpoint."
            return true
        }

        if (first == endpoint) {
            statusText.text =
                "Choose a different target endpoint."
            return true
        }

        val created =
            createConnectionFromEndpoints(
                first,
                endpoint
            )

        if (created) {
            linkStartEndpoint = null
            setLinkMode(false)
            return false
        }

        return true
    }

    private fun createConnectionFromEndpoints(
        from: WorkspaceConnectionEndpoint,
        to: WorkspaceConnectionEndpoint
    ): Boolean {
        val projectId =
            currentProjectId ?: run {
                statusText.text =
                    "No project is open."
                return false
            }

        if (from == to) {
            statusText.text =
                "Choose two different endpoints."
            return false
        }

        val duplicate =
            workspaceConnections.any { existing ->
                (
                    existing.from == from &&
                        existing.to == to
                ) ||
                    (
                        existing.from == to &&
                            existing.to == from
                    )
            }

        if (duplicate) {
            statusText.text =
                "These endpoints are already connected."
            return false
        }

        createConnection(
            from = from,
            to = to
        )

        return workspaceConnections.any { existing ->
            existing.projectId == projectId &&
                existing.from == from &&
                existing.to == to
        }
    }

    private fun createConnection(
        from: WorkspaceConnectionEndpoint,
        to: WorkspaceConnectionEndpoint
    ) {
        val projectId =
            currentProjectId ?: run {
                statusText.text =
                    "No project is open."
                return
            }

        if (from == to) {
            statusText.text =
                "Choose two different endpoints."
            return
        }

        val duplicate =
            workspaceConnections.any { existing ->
                (
                    existing.from == from &&
                        existing.to == to
                ) ||
                    (
                        existing.from == to &&
                            existing.to == from
                    )
            }

        if (duplicate) {
            statusText.text =
                "These endpoints are already connected."
            return
        }

        workspaceConnections +=
            WorkspaceConnection(
                id = ConnectionId.new(),
                projectId = projectId,
                from = from,
                to = to,
                type = ConnectionType.RELATED
            )

        connectionOverlay.setConnections(
            workspaceConnections
        )

        saveWorkspaceState()

        statusText.text =
            "Connection created."
    }

    private fun createConnectionFromGesture(
        from: WorkspaceConnectionEndpoint,
        overlayX: Float,
        overlayY: Float
    ) {
        val projectId =
            currentProjectId ?: return

        val to =
            findConnectionEndpointAt(
                overlayX,
                overlayY
            )

        if (to == null) {
            statusText.text =
                "Release on another linkable endpoint."
            return
        }

        if (from == to) {
            statusText.text =
                "A connection needs two different endpoints."
            return
        }

        val duplicate =
            workspaceConnections.any { existing ->
                (
                    existing.from == from &&
                        existing.to == to
                ) || (
                    existing.from == to &&
                        existing.to == from
                )
            }

        if (duplicate) {
            statusText.text =
                "These endpoints are already connected."
            return
        }

        createConnection(
            from = from,
            to = to
        )
    }

    private fun findConnectionEndpointAt(
        overlayX: Float,
        overlayY: Float
    ): WorkspaceConnectionEndpoint? {
        val workspacePoint =
            pointInView(
                connectionOverlay,
                workspaceView,
                overlayX,
                overlayY
            )

        workspaceView.findWorkspaceObjectAt(
            workspacePoint.x,
            workspacePoint.y
        )?.let { objectId ->
            return WorkspaceConnectionEndpoint.WorkspaceObject(
                objectId = objectId
            )
        }

        workspaceView.findWorkspaceInkPointAt(
            workspacePoint.x,
            workspacePoint.y
        )?.let { hit ->
            return WorkspaceConnectionEndpoint.WorkspaceInk(
                strokeId = hit.first,
                pointIndex = hit.second
            )
        }

        val documentPoint =
            pointInView(
                connectionOverlay,
                documentViewport,
                overlayX,
                overlayY
            )

        val documentId =
            currentDocumentId

        if (documentId != null) {
            val sourceAnchor =
                documentViewport.sourceAnchorAt(
                    documentId = documentId,
                    viewX = documentPoint.x,
                    viewY = documentPoint.y
                )

            if (sourceAnchor != null) {
                return WorkspaceConnectionEndpoint.DocumentSource(
                    documentId = documentId,
                    sourceAnchor = sourceAnchor
                )
            }
        }

        return null
    }

    private fun focusConnectionSource(
        connection: WorkspaceConnection
    ) {
        when (val target = connection.to) {
            is WorkspaceConnectionEndpoint.WorkspaceObject -> {
                if (
                    workspaceView.selectWorkspaceObject(
                        target.objectId
                    )
                ) {
                    statusText.text =
                        "Connected workspace object selected."
                } else {
                    statusText.text =
                        "Connected workspace object is unavailable."
                }
            }

            is WorkspaceConnectionEndpoint.WorkspaceInk -> {
                statusText.text =
                    "Connected handwritten ink is not yet navigable."
            }

            is WorkspaceConnectionEndpoint.DocumentSource -> {
                val documentId =
                    currentDocumentId

                if (
                    documentId == null ||
                    documentId != target.documentId
                ) {
                    statusText.text =
                        "Connection belongs to another document."
                    return
                }

                val pageText =
                    pageTexts.getOrNull(
                        target.sourceAnchor.pageIndex
                    ) ?: run {
                        statusText.text =
                            "Connected source page is unavailable."
                        return
                    }

                val start =
                    target.sourceAnchor.range.startCharacter

                val end =
                    target.sourceAnchor.range.endCharacter

                if (
                    start < 0 ||
                    end < start ||
                    end > pageText.text.length
                ) {
                    statusText.text =
                        "Source text changed; exact anchor rejected."
                    return
                }

                val actualText =
                    pageText.text.substring(
                        start,
                        end
                    )

                if (
                    actualText !=
                        target.sourceAnchor.selectedText
                ) {
                    statusText.text =
                        "Source text changed; exact anchor rejected."
                    return
                }

                documentViewport.focusSelection(
                    pageIndex =
                        target.sourceAnchor.pageIndex,
                    startCharacter =
                        start,
                    endCharacter =
                        end
                )

                statusText.text =
                    "Connected source passage focused."
            }
        }
    }

    private fun updateAnnotationHistoryButtons() {
        val surface =
            lastAnnotationHistorySurface

        undoButton.isEnabled =
            when (surface) {
                AnnotationHistorySurface.DOCUMENT ->
                    documentViewport.canUndoAnnotations()

                AnnotationHistorySurface.WORKSPACE ->
                    workspaceView.canUndoAnnotations()

                null ->
                    false
            }

        redoButton.isEnabled =
            when (surface) {
                AnnotationHistorySurface.DOCUMENT ->
                    documentViewport.canRedoAnnotations()

                AnnotationHistorySurface.WORKSPACE ->
                    workspaceView.canRedoAnnotations()

                null ->
                    false
            }
    }

    private fun updateAnnotationToolButtons() {
        val activeTool =
            documentViewport.getInkTool()

        val selectActive =
            !linkMode && activeTool == null

        val penActive =
            !linkMode && activeTool == InkTool.PEN

        val highlightActive =
            !linkMode && activeTool == InkTool.HIGHLIGHTER

        val eraserActive =
            !linkMode && activeTool == InkTool.ERASER

        val linkActive =
            linkMode

        applyToolSelectionState(
            selectToolButton,
            selectActive
        )

        applyToolSelectionState(
            penToolButton,
            penActive
        )

        applyToolSelectionState(
            highlightToolButton,
            highlightActive
        )

        applyToolSelectionState(
            eraserToolButton,
            eraserActive
        )

        applyToolSelectionState(
            linkToolButton,
            linkActive
        )

        selectToolButton.isEnabled = true
        penToolButton.isEnabled = true
        highlightToolButton.isEnabled = true
        eraserToolButton.isEnabled = true
        linkToolButton.isEnabled = true

        updateAnnotationHistoryButtons()
    }

    private fun applyToolSelectionState(
        button: Button,
        selected: Boolean
    ) {
        button.isSelected = selected

        button.alpha =
            if (selected) {
                1f
            } else {
                0.58f
            }

        button.backgroundTintList =
            if (selected) {
                ColorStateList.valueOf(
                    Color.rgb(
                        224,
                        228,
                        255
                    )
                )
            } else {
                ColorStateList.valueOf(
                    Color.TRANSPARENT
                )
            }

        button.contentDescription =
            when (button) {
                selectToolButton ->
                    if (selected) {
                        "Select tool, selected"
                    } else {
                        "Select tool"
                    }

                penToolButton ->
                    if (selected) {
                        "Pen tool, selected"
                    } else {
                        "Pen tool"
                    }

                highlightToolButton ->
                    if (selected) {
                        "Highlighter tool, selected"
                    } else {
                        "Highlighter tool"
                    }

                eraserToolButton ->
                    if (selected) {
                        "Eraser tool, selected"
                    } else {
                        "Eraser tool"
                    }

                linkToolButton ->
                    if (selected) {
                        "Link tool, selected"
                    } else {
                        "Link tool"
                    }

                else ->
                    button.contentDescription
            }
    }

    private fun createWorkspaceNote() {
        val projectId = currentProjectId ?: return
        val documentId = currentDocumentId

        val selectedObjectId = workspaceView.selectedWorkspaceObjectId()

        val selectionAnchor =
            if (currentSelection != null &&
                documentId != null &&
                currentSelection!!.pageIndex in pageTexts.indices
            ) {
                SourceAnchorFactory.create(
                    documentId = documentId,
                    pageText = pageTexts[currentSelection!!.pageIndex],
                    selection = currentSelection!!
                )
            } else {
                null
            }

        val linkedExcerptId =
            selectionAnchor?.let { workspaceView.findExcerptIdForSourceAnchor(it) }
                ?: selectedObjectId?.takeIf {
                    workspaceView.sourceAnchorForObject(it) != null &&
                        workspaceView.getWorkspaceNote(it) == null
                }

        val sourceAnchor =
            selectionAnchor
                ?: linkedExcerptId?.let { workspaceView.sourceAnchorForObject(it) }

        val editor = EditText(this).apply {
            setSingleLine(false)
            minLines = 6
            gravity = Gravity.TOP or Gravity.START
            setPadding(dp(20), dp(16), dp(20), dp(16))
            hint = "Write a note…"
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (sourceAnchor != null || linkedExcerptId != null) "New linked note" else "New workspace note")
            .setView(editor)
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("ADD", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val text = editor.text.toString().trim()
                if (text.isEmpty()) {
                    editor.error = "Note text is required"
                    return@setOnClickListener
                }
                val note = WorkspaceNote(
                    objectId = WorkspaceObjectId.new(),
                    projectId = projectId,
                    text = text,
                    sourceAnchor = sourceAnchor,
                    linkedExcerptId = linkedExcerptId
                )
                workspaceView.addNote(projectId, note)
                saveWorkspaceState()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun editWorkspaceNote(note: WorkspaceNote) {
        val editor = EditText(this).apply {
            setSingleLine(false)
            minLines = 6
            gravity = Gravity.TOP or Gravity.START
            setPadding(dp(20), dp(16), dp(20), dp(16))
            setText(note.text)
            setSelection(text.length)
        }

        val builder = AlertDialog.Builder(this)
            .setTitle("Edit note")
            .setView(editor)
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("SAVE", null)

        note.sourceAnchor?.let { anchor ->
            builder.setNeutralButton("GO TO SOURCE", null)
        }

        val dialog = builder.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val text = editor.text.toString().trim()
                if (text.isEmpty()) {
                    editor.error = "Note text is required"
                    return@setOnClickListener
                }
                if (workspaceView.updateWorkspaceNoteText(note.objectId, text)) {
                    saveWorkspaceState()
                    dialog.dismiss()
                }
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                note.sourceAnchor?.let { focusSourceAnchor(it) }
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun focusSourceAnchor(anchor: com.smartnotes.core.model.SourceAnchor) {
        val documentId = currentDocumentId ?: return
        if (anchor.documentId != documentId) return
        val pageText = pageTexts.getOrNull(anchor.pageIndex) ?: return
        if (anchor.range.endCharacter > pageText.text.length) return

        documentViewport.focusSelection(
            anchor.pageIndex,
            anchor.range.startCharacter,
            anchor.range.endCharacter
        )
    }

    private fun createExcerptFromSelection() {
        val selection =
            currentSelection ?: return

        val documentId =
            currentDocumentId ?: return

        val projectId =
            currentProjectId ?: return

        val pageText =
            pageTexts.getOrNull(
                selection.pageIndex
            ) ?: return

        try {
            val sourceAnchor =
                SourceAnchorFactory.create(
                    documentId = documentId,
                    pageText = pageText,
                    selection = selection
                )

            val excerpt =
                Excerpt(
                    objectId =
                        WorkspaceObjectId.new(),
                    sourceAnchor =
                        sourceAnchor,
                    displayText =
                        selection.selectedText
                )

            workspaceView.addExcerpt(
                projectId = projectId,
                excerpt = excerpt
            )

            saveWorkspaceState()

            android.util.Log.i(
                "DocumentWorkspace",
                "EXCERPT_CREATED " +
                    "objectId=${excerpt.objectId.value} " +
                    "documentId=${documentId.value} " +
                    "page=${sourceAnchor.pageIndex} " +
                    "start=${sourceAnchor.range.startCharacter} " +
                    "end=${sourceAnchor.range.endCharacter}"
            )
        } catch (
            error: Throwable
        ) {
            android.util.Log.e(
                "DocumentWorkspace",
                "EXCERPT_CREATION_FAILED",
                error
            )

              statusText.text =
                  "Unable to create excerpt: " +
                      (
                          error.message
                              ?: error.javaClass.simpleName
                      )
          }
      }

    private fun focusExcerptSource(
        excerpt: Excerpt
    ) {
        val documentId =
            currentDocumentId

        if (
            documentId == null ||
            excerpt.sourceAnchor.documentId !=
                documentId
        ) {
            return
        }

        val anchor =
            excerpt.sourceAnchor

        val pageText =
            pageTexts.getOrNull(
                anchor.pageIndex
            )

        if (pageText == null) {
            return
        }

        if (
            anchor.range.endCharacter >
                pageText.text.length
        ) {
            return
        }

        val actualText =
            pageText.text.substring(
                anchor.range.startCharacter,
                anchor.range.endCharacter
            )

        if (
            actualText !=
                anchor.selectedText
        ) {
            return
        }

        documentViewport.focusSelection(
            pageIndex =
                anchor.pageIndex,
            startCharacter =
                anchor.range.startCharacter,
            endCharacter =
                anchor.range.endCharacter
        )

        android.util.Log.i(
            "DocumentWorkspace",
            "EXCERPT_SOURCE_RESTORED " +
                "documentId=${documentId.value} " +
                "page=${anchor.pageIndex} " +
                "start=${anchor.range.startCharacter} " +
                "end=${anchor.range.endCharacter}"
        )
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
        }

        loadPdf(uri)
    }

    private fun loadPdf(
        uri: Uri,
        restoreState: PersistedWorkspaceState? = null
    ) {
        openButton.isEnabled =
            false

        addExcerptButton.isEnabled =
            false

        progressBar.visibility =
            ProgressBar.VISIBLE

        statusText.text =
            "Opening PDF…"

        currentSelection =
            null

        if (restoreState == null) {
            workspacePersistence.clear()
        }

        currentSourceUri =
            uri.toString()

        currentDisplayName =
            restoreState?.displayName
                ?: resolveDisplayName(uri)

        currentProjectId =
            restoreState?.projectId
                ?: ProjectId.new()

        currentDocumentId =
            restoreState?.documentId
                ?: DocumentId.new()

        addNoteButton.isEnabled = currentProjectId != null

        workspaceView.clearObjects()
        workspaceView.resetCamera()

        workspaceConnections.clear()
        connectionOverlay.setConnections(
            emptyList()
        )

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

                  documentRenderJob?.cancel()
                  documentRenderJob = null

                  loadedPageCount = pageCount
                  renderedPageIndex = -1

                  statusText.text =
                      "Preparing $pageCount pages…"

                  val pageSizes =
                      withContext(
                          Dispatchers.IO
                      ) {
                          documentEngine.pageSizes(
                              handle
                          )
                      }

                  require(
                      pageSizes.size == pageCount
                  ) {
                      "PDF page-size metadata is inconsistent."
                  }

                  pageTexts.clear()

                  for (
                      pageIndex in
                      0 until pageCount
                  ) {
                      statusText.text =
                          "Reading page ${
                              pageIndex + 1
                          } of $pageCount…"

                      val pageText =
                          withContext(
                              Dispatchers.IO
                          ) {
                              documentEngine.extractText(
                                  handle,
                                  pageIndex
                              )
                          }

                      pageTexts +=
                          pageText

                      android.util.Log.i(
                          "DocumentWorkspace",
                          "PAGE_TEXT_READY " +
                              "page=$pageIndex " +
                              "textLength=${pageText.text.length} " +
                              "characters=${pageText.characters.size}"
                      )
                  }

                  val pages =
                      pageSizes.map { pageSize ->
                          DocumentViewport.Page(
                              widthPixels =
                                  pageSize.widthPixels,
                              heightPixels =
                                  pageSize.heightPixels,
                              text =
                                  pageTexts[
                                      pageSize.pageIndex
                                  ],
                              bitmap =
                                  null
                          )
                      }

                  documentViewport.setPages(
                      pages
                  )

                  statusText.text =
                      "Rendering page 1 of $pageCount…"

                  val firstPageBitmap =
                      withContext(
                          Dispatchers.IO
                      ) {
                          documentEngine.render(
                              handle,
                              0,
                              RenderViewport(
                                  widthPixels =
                                      RENDER_WIDTH_PIXELS,
                                  heightPixels =
                                      RENDER_HEIGHT_PIXELS,
                                  scale = 1.0f
                              )
                          ).bitmap
                      }

                  documentViewport.setPageBitmap(
                      pageIndex = 0,
                      bitmap = firstPageBitmap
                  )

                    // FIRST_PAGE_READY_HIDE_SPINNER
                    progressBar.visibility =
                        ProgressBar.GONE


                  renderedPageIndex = 0

                  statusText.text =
                      "Page 1 of $pageCount • " +
                          "${
                              pageTexts.sumOf {
                                  it.text.length
                              }
                          } text chars"

                  android.util.Log.i(
                      "DocumentWorkspace",
                      "PDF_FIRST_PAGE_READY " +
                          "pages=$pageCount"
                  )

                  documentRenderJob =
                      activityScope.launch(
                          Dispatchers.IO
                      ) {
                          try {
                              for (
                                  pageIndex in
                                  1 until pageCount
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

                                  withContext(
                                      Dispatchers.Main.immediate
                                  ) {
                                      if (
                                          documentHandle == handle &&
                                          pageIndex <
                                              loadedPageCount
                                      ) {
                                          documentViewport.setPageBitmap(
                                              pageIndex =
                                                  pageIndex,
                                              bitmap =
                                                  renderedPage.bitmap
                                          )

                                          renderedPageIndex =
                                              pageIndex

                                          statusText.text =
                                              "Page ${
                                                  pageIndex + 1
                                              } of $pageCount • " +
                                                  "${
                                                      pageTexts.sumOf {
                                                          it.text.length
                                                      }
                                                  } text chars"
                                      } else {
                                          if (
                                              !renderedPage.bitmap.isRecycled
                                          ) {
                                              renderedPage.bitmap.recycle()
                                          }
                                      }
                                  }
                              }

                              withContext(
                                  Dispatchers.Main.immediate
                              ) {
                                  if (
                                      documentHandle == handle
                                  ) {
                                      statusText.text =
                                          "Page 1 of $pageCount • " +
                                              "${
                                                  pageTexts.sumOf {
                                                      it.text.length
                                                  }
                                              } text chars"

                                      android.util.Log.i(
                                          "DocumentWorkspace",
                                          "PDF_BACKGROUND_RENDER_COMPLETE " +
                                              "pages=$pageCount"
                                      )
                                  }
                              }
                          } catch (
                              cancelled: CancellationException
                          ) {
                              android.util.Log.i(
                                  "DocumentWorkspace",
                                  "PDF_BACKGROUND_RENDER_CANCELLED"
                              )
                          } catch (
                              renderError: Throwable
                          ) {
                              android.util.Log.e(
                                  "DocumentWorkspace",
                                  "PDF_BACKGROUND_RENDER_FAILED",
                                  renderError
                              )
                          }
                      }



                if (restoreState != null) {
                    workspaceView.restorePersistenceState(
                        objects =
                            restoreState.objects,
                        cameraX =
                            restoreState.cameraX,
                        cameraY =
                            restoreState.cameraY,
                        zoom =
                            restoreState.zoom
                    )

                    workspaceConnections.clear()

                    restoreState.connections.forEach { persisted ->
                        workspaceConnections +=
                            WorkspaceConnection(
                                id =
                                    persisted.id,
                                projectId =
                                    persisted.projectId,
                                from =
                                    persisted.from,
                                to =
                                    persisted.to,
                                type =
                                    persisted.type
                            )
                    }

                    connectionOverlay.setConnections(
                        workspaceConnections
                    )

                    val restoredStrokes =
                        restoreState.strokes.map { persisted ->
                            Stroke(
                                id = persisted.id,
                                points = persisted.points,
                                tool = persisted.tool,
                                width = persisted.width,
                                opacity = persisted.opacity,
                                colorArgb = persisted.colorArgb,
                                coordinateSpace =
                                    persisted.coordinateSpace
                            )
                        }

                    workspaceView.setStrokes(
                        restoredStrokes
                    )

                    val restoredDocumentStrokes =
                        restoreState.documentStrokes.mapNotNull { persisted ->
                            if (
                                persisted.pageIndex !in
                                    pageTexts.indices
                            ) {
                                android.util.Log.w(
                                    "DocumentWorkspace",
                                    "DOCUMENT_STROKE_REJECTED " +
                                        "invalidPage=${persisted.pageIndex}"
                                )
                                null
                            } else {
                                DocumentViewport.DocumentStroke(
                                    pageIndex =
                                        persisted.pageIndex,
                                    stroke =
                                        Stroke(
                                            id = persisted.id,
                                            points = persisted.points,
                                            tool = persisted.tool,
                                            width = persisted.width,
                                            opacity = persisted.opacity,
                                            colorArgb =
                                                persisted.colorArgb,
                                            coordinateSpace =
                                                persisted.coordinateSpace
                                        )
                                )
                            }
                        }

                    documentViewport.setDocumentStrokes(
                        restoredDocumentStrokes
                    )

                    android.util.Log.i(
                        "DocumentWorkspace",
                        "PERSISTED_WORKSPACE_RESTORED " +
                            "objects=${restoreState.objects.size} " +
                            "strokes=${restoredStrokes.size} " +
                            "documentId=${restoreState.documentId.value}"
                    )
                }

                saveWorkspaceState()

                statusText.text =
                    "Page 1 of $pageCount • " +
                        "${
                            pageTexts.sumOf {
                                it.text.length
                            }
                        } text chars"

                android.util.Log.i(
                    "DocumentWorkspace",
                    "PDF_LOAD_SUCCESS pages=$pageCount " +
                        "documentId=${currentDocumentId?.value}"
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

                currentProjectId =
                    null

                currentDocumentId =
                    null

                currentSelection =
                    null

                currentSourceUri =
                    null

                currentDisplayName =
                    null

                workspacePersistence.clear()

                documentViewport.clearPages()
                workspaceView.clearObjects()

                clearRenderedBitmaps()

                statusText.text =
                    "Unable to open PDF: " +
                        (
                            error.message
                                ?: error.javaClass.simpleName
                            )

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
        documentRenderJob?.cancel()
        documentRenderJob = null

        loadedPageCount = 0
        renderedPageIndex = -1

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
            ?.ifBlank {
                null
            }
            ?: "PDF document"
    }

    private fun saveWorkspaceState() {
        val projectId =
            currentProjectId ?: return

        val documentId =
            currentDocumentId ?: return

        val sourceUri =
            currentSourceUri ?: return

        val displayName =
            currentDisplayName ?: return

        val camera =
            workspaceView.exportCameraState()

        val state =
            PersistedWorkspaceState(
                projectId =
                    projectId,
                documentId =
                    documentId,
                sourceUri =
                    sourceUri,
                displayName =
                    displayName,
                cameraX =
                    camera.first,
                cameraY =
                    camera.second,
                zoom =
                    camera.third,
                objects =
                    workspaceView.exportPersistenceState(),
                connections =
                    workspaceConnections.map { connection ->
                        PersistedWorkspaceConnection(
                            id = connection.id,
                            projectId = connection.projectId,
                            from = connection.from,
                            to = connection.to,
                            type = connection.type
                        )
                    },
                strokes =
                    workspaceView.getStrokes().map { stroke ->
                        PersistedWorkspaceStroke(
                            id = stroke.id,
                            points = stroke.points,
                            tool = stroke.tool,
                            width = stroke.width,
                            opacity = stroke.opacity,
                            colorArgb = stroke.colorArgb,
                            coordinateSpace =
                                stroke.coordinateSpace
                        )
                    },
                documentStrokes =
                    documentViewport.getDocumentStrokes()
                        .map { documentStroke ->
                            val stroke =
                                documentStroke.stroke

                            PersistedDocumentStroke(
                                pageIndex =
                                    documentStroke.pageIndex,
                                id = stroke.id,
                                points = stroke.points,
                                tool = stroke.tool,
                                width = stroke.width,
                                opacity = stroke.opacity,
                                colorArgb =
                                    stroke.colorArgb,
                                coordinateSpace =
                                    stroke.coordinateSpace
                            )
                        }
            )

        workspacePersistence.save(
            state
        )

        android.util.Log.i(
            "DocumentWorkspace",
            "WORKSPACE_STATE_SAVED " +
                "objects=${state.objects.size} " +
                "connections=${state.connections.size} " +
                "strokes=${state.strokes.size} " +
                "documentStrokes=${state.documentStrokes.size} " +
                "documentId=${documentId.value}"
        )
    }


    private fun showToolPalette(
        anchor: View,
        title: String,
        actions: List<Pair<String, () -> Unit>>
    ) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                dp(8),
                dp(8),
                dp(8),
                dp(8)
            )
            setBackgroundColor(
                Color.WHITE
            )
            elevation = dp(8).toFloat()
        }

        val titleView = TextView(this).apply {
            text = title
            textSize = 14f
            setTextColor(Color.rgb(32, 33, 36))
            setPadding(
                dp(12),
                dp(8),
                dp(12),
                dp(8)
            )
        }

        container.addView(
            titleView,
            LinearLayout.LayoutParams(
                dp(220),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        actions.forEach { (label, action) ->
            val item = TextView(this).apply {
                text = label
                textSize = 15f
                setTextColor(Color.rgb(32, 33, 36))
                gravity = Gravity.CENTER_VERTICAL
                setPadding(
                    dp(14),
                    dp(12),
                    dp(14),
                    dp(12)
                )

                setOnClickListener {
                    action()
                }
            }

            container.addView(
                item,
                LinearLayout.LayoutParams(
                    dp(220),
                    dp(48)
                )
            )
        }

        val popup = PopupWindow(
            container,
            dp(220),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        ).apply {
            isOutsideTouchable = true
            elevation = dp(8).toFloat()
            setBackgroundDrawable(
                android.graphics.drawable.ColorDrawable(
                    Color.WHITE
                )
            )
        }

        container.tag = popup

        popup.setOnDismissListener {
            container.tag = null
        }

        popup.showAsDropDown(
            anchor,
            0,
            dp(4)
        )
    }

    private fun styleToolbarIcon(
        button: Button,
        drawableRes: Int,
        description: String
    ) {
        val drawable =
            resources.getDrawable(
                drawableRes,
                theme
            ).mutate()

        drawable.setTint(
            Color.rgb(32, 33, 36)
        )

        button.text = ""
        button.contentDescription = description
        button.gravity = Gravity.CENTER
        button.setCompoundDrawablesWithIntrinsicBounds(
            drawable,
            null,
            null,
            null
        )

        button.setPadding(
            dp(10),
            dp(10),
            dp(10),
            dp(10)
        )

        button.minWidth = dp(44)
        button.minHeight = dp(44)
        button.minimumWidth = dp(44)
        button.minimumHeight = dp(44)

        button.background =
            android.graphics.drawable.GradientDrawable().apply {
                shape =
                    android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.TRANSPARENT)
            }

        button.setAllCaps(false)
    }

    private fun dp(
        value: Int
    ): Int {
        return (
            value *
                resources.displayMetrics.density
            ).toInt()
    }

    override fun onSaveInstanceState(
        outState: Bundle
    ) {
        saveWorkspaceState()

        super.onSaveInstanceState(
            outState
        )
    }

    override fun onDestroy() {
        saveWorkspaceState()

        documentViewport.clearPages()

        workspaceView.clearObjects()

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
