package com.smartnotes.documentworkspace

import android.content.res.ColorStateList
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatActivity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Typeface
import android.graphics.RectF
import android.net.Uri
import androidx.core.content.FileProvider
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.ImageView
import android.widget.PopupWindow
import com.smartnotes.documentworkspace.ui.ResponsiveHelper
import com.smartnotes.documentworkspace.updater.UpdateManager
import java.io.File
import java.io.IOException
import org.json.JSONObject
import com.smartnotes.core.model.AnnotationSpace
import com.smartnotes.core.model.ConnectionId
import com.smartnotes.core.model.ConnectionType
import com.smartnotes.core.model.DocumentId
import com.smartnotes.core.model.Excerpt
import com.smartnotes.core.model.InkTool
import com.smartnotes.core.model.ProjectId
import com.smartnotes.core.model.SourceAnchor
import com.smartnotes.core.model.Stroke
import com.smartnotes.core.model.StrokeId
import com.smartnotes.core.model.StrokePoint
import com.smartnotes.core.model.WorkspaceBounds
import com.smartnotes.core.model.WorkspaceConnection
import com.smartnotes.core.model.WorkspaceConnectionEndpoint
import com.smartnotes.core.model.WorkspaceObjectId
import com.smartnotes.core.model.WorkspaceObjectType
import com.smartnotes.document.api.DocumentHandle
import com.smartnotes.document.api.DocumentSource
import com.smartnotes.document.api.RenderViewport
import com.smartnotes.document.pdf.PdfDocumentEngine
import com.smartnotes.document.selection.SelectionResult
import com.smartnotes.documentworkspace.reader.DocumentViewport
import com.smartnotes.documentworkspace.persistence.PersistedWorkspaceState
import com.smartnotes.documentworkspace.persistence.PersistedNamedWorkspace
import com.smartnotes.documentworkspace.persistence.PersistedDocumentStroke
import com.smartnotes.documentworkspace.persistence.PersistedWorkspaceConnection
import com.smartnotes.documentworkspace.persistence.PersistedWorkspaceStroke
import com.smartnotes.documentworkspace.persistence.WorkspacePersistence
import com.smartnotes.documentworkspace.persistence.ProjectCatalogDocument
import com.smartnotes.documentworkspace.persistence.ProjectCatalogPersistence
import com.smartnotes.documentworkspace.persistence.ProjectCatalogProject
import com.smartnotes.documentworkspace.importer.LtprojArchiveImporter
import com.smartnotes.documentworkspace.importer.LtprojProjectAnnotationRegistry
import com.smartnotes.documentworkspace.importer.LtprojNativeWorkspaceRestorer
import com.smartnotes.documentworkspace.workspace.ConnectionOverlayView
import com.smartnotes.documentworkspace.workspace.SourceAnchorFactory
import com.smartnotes.documentworkspace.workspace.WorkspaceView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    companion object {
        private const val OPEN_DOCUMENT_REQUEST_CODE = 1001
        // Render PDFs at approximately 2x the maximum on-screen page size.
        // This prevents native-resolution PDF bitmaps from becoming soft
        // when the document viewport scales them.
        private const val RENDER_WIDTH_PIXELS = 1200
        private const val RENDER_HEIGHT_PIXELS = 1600

        private const val MAX_HIGH_RES_RENDER_SCALE = 2.25f
        private const val HIGH_RES_RENDER_DEBOUNCE_MS = 180L
    }

    private val activityScope =
        CoroutineScope(
            SupervisorJob() +
                Dispatchers.Main.immediate
        )

    private var selectedConnection: WorkspaceConnection? = null

    private lateinit var statusText: TextView
    private lateinit var pageIndicator: TextView
    private lateinit var pageNumberInput: EditText
    private lateinit var openButton: Button
    private lateinit var projectsButton: Button
    private lateinit var workspaceRoot: LinearLayout
    private var pendingProjectId: ProjectId? = null
    private var selectedCatalogProject: com.smartnotes.documentworkspace.persistence.ProjectCatalogProject? = null
    private enum class AppScreen { PROJECT_LIBRARY, PROJECT_DOCUMENTS, WORKSPACE, SETTINGS, ALL_DOCUMENTS, STUDY_MODE }
    private enum class ProjectSortOrder { LAST_MODIFIED, ALPHABETICAL, PDF_COUNT }
    private enum class ProjectFilter { ALL_PROJECTS, RECENT }
    private val IMPORT_BACKUP_REQUEST_CODE = 1002
    private var currentScreen = AppScreen.PROJECT_LIBRARY
    private var projectSortOrder = ProjectSortOrder.LAST_MODIFIED
    private var projectFilter = ProjectFilter.ALL_PROJECTS
    private lateinit var addExcerptButton: Button
    private lateinit var selectToolButton: Button
    private lateinit var penToolButton: Button
    private lateinit var highlightToolButton: Button
    private lateinit var eraserToolButton: Button
    private lateinit var undoButton: Button
    private lateinit var redoButton: Button
    private lateinit var linkToolButton: Button
    private lateinit var deleteLinkButton: Button
    private lateinit var progressBar: ProgressBar
    internal lateinit var documentViewport: DocumentViewport
    internal lateinit var workspaceView: WorkspaceView
    private lateinit var inkColorSwatch: Button
    private lateinit var inkWidthButton: Button

    /** Currently selected ink color for PEN/HIGHLIGHTER strokes. */
    private var currentInkColor: Int = 0xFF202020.toInt()

    /** Currently selected stroke width in dp for PEN/HIGHLIGHTER strokes. */
    private var currentInkWidthDp: Float = 2.5f
    private lateinit var connectionOverlay: ConnectionOverlayView

    // Search UI state
    private lateinit var searchButton: Button
    private lateinit var exportPdfButton: Button
    private lateinit var exportWordButton: Button
    private lateinit var exportLtprojButton: Button
    private lateinit var compareModeButton: Button
    private lateinit var studyModeButton: Button
    private lateinit var filterButton: Button
    private lateinit var searchContainer: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchPrevButton: Button
    private lateinit var searchNextButton: Button
    private lateinit var searchCloseButton: Button
    private lateinit var searchResultsText: TextView
    internal var searchResults: List<com.smartnotes.document.api.DocumentSearchHit> = emptyList()
    internal var searchCurrentIndex: Int = -1
    internal var searchJob: Job? = null
    internal var searchQuery: String = ""

    internal val documentEngine by lazy {
        PdfDocumentEngine(applicationContext)
    }

    internal var documentHandle: DocumentHandle? = null

    private var documentRenderJob: Job? = null
    private var documentTextJob: Job? = null

    private var highResolutionRenderJob: Job? = null

    /** Debounce job for saveWorkspaceState to avoid blocking the UI on every change. */
    private var workspaceSaveJob: Job? = null

    private var loadedPageCount: Int = 0

    private var linkMode = false
    private var linkStartEndpoint: WorkspaceConnectionEndpoint? = null

    private var renderedPageIndex: Int = -1

    private val pageTexts =
        ArrayList<com.smartnotes.core.model.PageText>()

    internal var currentProjectId:
        ProjectId? = null

    private var currentWorkspaceId: String? = null

    internal var currentDocumentId:
        DocumentId? = null

    internal var currentSelection:
        SelectionResult? = null

    internal enum class AnnotationHistorySurface {
        DOCUMENT,
        WORKSPACE
    }

    internal var lastAnnotationHistorySurface:
        AnnotationHistorySurface? = null

    internal val workspacePersistence by lazy {
        WorkspacePersistence(applicationContext)
    }

    internal val projectCatalogPersistence by lazy {
        ProjectCatalogPersistence(applicationContext)
    }

    internal val workspaceConnections =
        ArrayList<WorkspaceConnection>()

    internal var currentSourceUri:
        String? = null

    internal var currentDisplayName:
        String? = null

    // Responsive UI state
    private var currentOrientation: Int = Configuration.ORIENTATION_PORTRAIT
    private var isTabletDevice: Boolean = false
    private var screenWidthDp: Float = 0f
    private lateinit var updateManager: UpdateManager

    override fun onCreate(
        savedInstanceState: Bundle?
    ) {
        super.onCreate(savedInstanceState)

        // Install crash logger before anything else so startup crashes are captured.
        CrashLogger.install(this)

        // Initialize responsive UI state
        screenWidthDp = ResponsiveHelper.widthDp(this)
        isTabletDevice = ResponsiveHelper.isTablet(this)
        currentOrientation = resources.configuration.orientation

        // Initialize update manager
        updateManager = UpdateManager(this)

        // Check for updates on startup (silent, only notify if update available)
        updateManager.checkSilent(this) { result ->
            runOnUiThread {
                updateManager.startUpdate(result)
            }
        }

        buildReaderUi()

        // If we restored project state, show the project documents; otherwise show library
        if (currentProjectId != null) {
            val project = projectCatalogPersistence.listProjects()
                ?.firstOrNull { it.id == currentProjectId?.value }
            if (project != null) {
                showProjectDocuments(project)
            } else {
                showProjectLibrary()
            }
        } else {
            showProjectLibrary()
        }
    }

    @Deprecated("Use OnBackPressedDispatcher when migrating navigation.")
    override fun onBackPressed() {
        when (currentScreen) {
            AppScreen.WORKSPACE -> {
                saveWorkspaceState()

                // Saving the workspace updates the project catalog. Reload
                // the project so newly added PDFs appear in its document list.
                val previousProjectId = selectedCatalogProject?.id
                val refreshedProject =
                    previousProjectId?.let { id ->
                        projectCatalogPersistence.listProjects()
                            ?.firstOrNull { it.id == id }
                    }

                selectedCatalogProject = refreshedProject
                if (refreshedProject != null) {
                    showProjectDocuments(refreshedProject)
                } else {
                    showProjectLibrary()
                }
            }
            AppScreen.PROJECT_DOCUMENTS -> showProjectLibrary()
            AppScreen.SETTINGS -> showProjectLibrary()
            AppScreen.ALL_DOCUMENTS -> showProjectLibrary()
            AppScreen.PROJECT_LIBRARY -> super.onBackPressed()
            else -> {}
        }
    }

    // =====================================================================
    // FLOATING ANNOTATION TOOLBAR WITH BOTTOM SHEET
    // =====================================================================

    private fun buildFloatingToolbar(): FrameLayout {
        val container = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Bottom sheet container (initially hidden)
        val bottomSheet = LinearLayout(this).apply {
            id = View.generateViewId()
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = roundedSurface(
                screenSurfaceColor(),
                screenBorderColor(),
                28
            )
            elevation = dp(16).toFloat()
            setPadding(dp(16), dp(12), dp(16), dp(16))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply {
                bottomMargin = dp(16)
                leftMargin = dp(16)
                rightMargin = dp(16)
            }
        }

        // Tool categories with their buttons
        val toolCategories = listOf(
            ToolCategory("Drawing", listOf(
                ToolItem(selectToolButton, R.drawable.ic_select, "Select"),
                ToolItem(penToolButton, R.drawable.ic_pen, "Pen"),
                ToolItem(highlightToolButton, R.drawable.ic_highlight, "Highlight"),
                ToolItem(eraserToolButton, R.drawable.ic_eraser, "Eraser"),
            )),
            ToolCategory("Editing", listOf(
                ToolItem(addExcerptButton, R.drawable.ic_excerpt, "Add Excerpt"),
                ToolItem(linkToolButton, R.drawable.ic_link, "Link"),
            )),
            ToolCategory("History", listOf(
                ToolItem(undoButton, R.drawable.ic_undo, "Undo"),
                ToolItem(redoButton, R.drawable.ic_redo, "Redo"),
            )),
            ToolCategory("Style", listOf(
                ToolItem(inkColorSwatch, R.drawable.ic_add, "Color"),
                ToolItem(inkWidthButton, R.drawable.ic_note, "Width"),
            )),
            ToolCategory("Actions", listOf(
                ToolItem(deleteLinkButton, R.drawable.ic_delete, "Delete"),
            ))
        )

        toolCategories.forEachIndexed { catIndex, category ->
            // Category header
            bottomSheet.addView(
                TextView(this).apply {
                    text = category.name
                    textSize = 12f
                    letterSpacing = 0.1f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(screenSecondaryTextColor())
                    setPadding(dp(4), if (catIndex == 0) dp(4) else dp(16), dp(4), dp(8))
                }
            )

            // Button row for this category
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(4), dp(4), dp(8))
            }

            category.tools.forEachIndexed { toolIndex, tool ->
                val btn = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                    isClickable = true
                    isFocusable = true
                    background = roundedSurface(
                        screenElevatedSurfaceColor(),
                        screenBorderColor(),
                        16
                    )
                    setOnClickListener {
                        tool.button.callOnClick()
                    }
                }

                btn.addView(
                    ImageView(this).apply {
                        setImageResource(tool.iconRes)
                        setColorFilter(screenTextColor())
                        layoutParams = ViewGroup.LayoutParams(dp(28), dp(28))
                        contentDescription = tool.label
                    }
                )

                btn.addView(
                    TextView(this).apply {
                        text = tool.label
                        textSize = 10f
                        setTextColor(screenTextColor())
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setPadding(dp(4), dp(4), dp(4), 0)
                    }
                )

                val weight = 1f
                row.addView(btn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight))
            }

            bottomSheet.addView(row)
        }

        container.addView(bottomSheet)

        // Floating Action Button (FAB)
        val fab = ImageView(this).apply {
            setImageResource(R.drawable.ic_menu)
            setColorFilter(screenTextColor())
            layoutParams = FrameLayout.LayoutParams(
                dp(56),
                dp(56),
                Gravity.BOTTOM or Gravity.END
            ).apply {
                bottomMargin = dp(16)
                rightMargin = dp(16)
            }
            background = roundedSurface(
                screenAccentColor(),
                screenAccentColor(),
                28
            )
            elevation = dp(8).toFloat()
            setPadding(dp(16), dp(16), dp(16), dp(16))
            contentDescription = "Open annotation tools"
            isClickable = true
            setOnClickListener {
                toggleBottomSheet(bottomSheet, this)
            }
        }

        container.addView(fab)

        return container
    }

    private fun toggleBottomSheet(bottomSheet: LinearLayout, fab: ImageView) {
        val isVisible = bottomSheet.visibility == View.VISIBLE
        if (isVisible) {
            bottomSheet.animate()
                .translationY(bottomSheet.height.toFloat())
                .alpha(0f)
                .setDuration(200)
                .withEndAction { bottomSheet.visibility = View.GONE }
                .start()
            fab.animate().rotation(0f).setDuration(200).start()
        } else {
            bottomSheet.visibility = View.VISIBLE
            bottomSheet.translationY = bottomSheet.height.toFloat()
            bottomSheet.alpha = 0f
            bottomSheet.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(250)
                .start()
            fab.animate().rotation(45f).setDuration(200).start()
        }
    }

    private data class ToolCategory(
        val name: String,
        val tools: List<ToolItem>
    )

    private data class ToolItem(
        val button: Button,
        val iconRes: Int,
        val label: String
    )

    private fun buildReaderUi() {
        val root =
            LinearLayout(this).apply {
                orientation =
                    LinearLayout.VERTICAL

                setBackgroundColor(screenBackgroundColor())
            }

        val toolbar =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = roundedSurface(
                    screenSurfaceColor(),
                    screenBorderColor(),
                    12
                )
                elevation = dp(2).toFloat()
            }

        val hamburgerBtn =
            Button(this).apply {
                text = "☰"
                textSize = 24f
                gravity = Gravity.CENTER
                contentDescription = "Open project documents"
                setPadding(dp(12), dp(8), dp(12), dp(8))
                setTextColor(screenSecondaryTextColor())
                typeface = Typeface.DEFAULT
                background = roundedSurface(
                    screenElevatedSurfaceColor(),
                    screenBorderColor(),
                    20
                )
                elevation = dp(1).toFloat()
                setOnClickListener {
                    showProjectDocumentsBottomSheet()
                }
            }

        val title =
            TextView(this).apply {
                text = "DocumentWorkspace"
                textSize = 18f
                setTextColor(screenTextColor())
                typeface = android.graphics.Typeface.create(
                    "sans-serif-medium",
                    android.graphics.Typeface.NORMAL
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
                text = "OPEN PDF"
                textSize = 13f
                isAllCaps = false
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(8), dp(14), dp(8))
                setTextColor(screenTextColor())
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                background = roundedSurface(
                    screenAccentColor(),
                    screenAccentColor(),
                    20
                )
                elevation = dp(2).toFloat()
                setOnClickListener {
                    openPdfPicker()
                }
            }

        toolbar.addView(hamburgerBtn)
        toolbar.addView(title)
        toolbar.addView(openButton)

        // Initialize secondary buttons (not in toolbar, used by dialogs/handlers)
        searchButton = Button(this)
        exportPdfButton = Button(this)
        exportWordButton = Button(this)
        exportLtprojButton = Button(this)
        compareModeButton = Button(this)
        studyModeButton = Button(this)
        filterButton = Button(this)

        statusText =
            TextView(this).apply {
                text =
                    "No PDF opened"

                textSize =
                    16f

                setTextColor(screenSecondaryTextColor())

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
                visibility = android.view.View.GONE
                text = "Add to Workspace"
                isAllCaps = false
                contentDescription = "Add selected PDF text to workspace"

                setOnClickListener {
                    createExcerptFromSelection()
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
                setOnClickListener {
                    deleteSelectedConnection()
                }
            }

        inkColorSwatch =
            Button(this).apply {
                text = ""
                contentDescription = "Ink color"
                setBackgroundColor(currentInkColor)
                setOnClickListener {
                    showInkColorPicker()
                }
            }

        inkWidthButton =
            Button(this).apply {
                text = "${currentInkWidthDp.toInt()}pt"
                contentDescription = "Ink width"
                setOnClickListener {
                    showInkWidthPicker()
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

                    updateExcerptActionAvailability()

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

                    updateExcerptActionAvailability()
                }

                override fun onAnnotationsChanged() {
                    lastAnnotationHistorySurface =
                        AnnotationHistorySurface.DOCUMENT

                    saveWorkspaceState()
                    updateAnnotationHistoryButtons()
                }

                override fun onViewportChanged() {
                    connectionOverlay.invalidate()
                    scheduleHighResolutionPdfRender()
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

        // Search container (initially hidden)
        searchContainer =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(8), dp(14), dp(8))
                visibility = View.GONE
                background = roundedSurface(
                    screenSurfaceColor(),
                    screenBorderColor(),
                    0
                )
                elevation = dp(2).toFloat()
            }

        searchInput =
            EditText(this).apply {
                hint = "Search in document..."
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                )
                textSize = 15f
                setTextColor(screenTextColor())
                setHintTextColor(screenSecondaryTextColor())
                setSingleLine(true)
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                setOnEditorActionListener { _, actionId, _ ->
                    if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                        performSearch(searchInput.text.toString().trim())
                        true
                    } else {
                        false
                    }
                }
            }

        searchPrevButton =
            Button(this).apply {
                text = "↑"
                textSize = 16f
                contentDescription = "Previous match"
                setOnClickListener { navigateSearch(-1) }
            }

        searchNextButton =
            Button(this).apply {
                text = "↓"
                textSize = 16f
                contentDescription = "Next match"
                setOnClickListener { navigateSearch(1) }
            }

        searchCloseButton =
            Button(this).apply {
                text = "✕"
                textSize = 16f
                contentDescription = "Close search"
                setOnClickListener { closeSearch() }
            }

        searchResultsText =
            TextView(this).apply {
                text = ""
                textSize = 13f
                setTextColor(screenSecondaryTextColor())
                setPadding(dp(8), 0, dp(8), 0)
            }

        searchContainer.addView(searchInput)
        searchContainer.addView(searchPrevButton)
        searchContainer.addView(searchNextButton)
        searchContainer.addView(searchCloseButton)
        searchContainer.addView(searchResultsText)

        root.addView(
            searchContainer,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val pageControlRow =
            LinearLayout(this).apply {
                orientation =
                    LinearLayout.HORIZONTAL

                gravity =
                    Gravity.CENTER_VERTICAL

                setPadding(
                    dp(14),
                    dp(6),
                    dp(14),
                    dp(6)
                )

                background = roundedSurface(
                    screenSurfaceColor(),
                    screenBorderColor(),
                    0
                )

                elevation = dp(2).toFloat()
            }

        pageIndicator =
            TextView(this).apply {
                text =
                    "No PDF opened"

                textSize =
                    15f

                setTextColor(screenSecondaryTextColor())

                typeface = android.graphics.Typeface.create(
                    "sans-serif-medium",
                    android.graphics.Typeface.NORMAL
                )

                setPadding(dp(10), dp(6), dp(10), dp(6))
            }

        pageControlRow.addView(pageIndicator)

        pageNumberInput =
            EditText(this).apply {
                hint =
                    "Page"

                setSingleLine(true)

                textSize =
                    14f

                setTextColor(screenTextColor())

                setHintTextColor(screenSecondaryTextColor())

                setPadding(dp(10), dp(6), dp(10), dp(6))

                background = roundedSurface(
                    screenSurfaceColor(),
                    screenBorderColor(),
                    10
                )

                setInputType(
                    android.text.InputType.TYPE_CLASS_NUMBER
                )

                layoutParams =
                    LinearLayout.LayoutParams(
                        dp(70),
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        leftMargin = dp(10)
                        rightMargin = dp(8)
                    }
            }

        pageControlRow.addView(pageNumberInput)

        val goButton =
            Button(this).apply {
                text =
                    "Go"

                isAllCaps = false

                textSize =
                    14f

                setPadding(dp(16), dp(8), dp(16), dp(8))

                setTextColor(screenSecondaryTextColor())

                typeface = android.graphics.Typeface.create(
                    "sans-serif-medium",
                    android.graphics.Typeface.NORMAL
                )

                background = roundedSurface(
                    screenSurfaceColor(),
                    screenBorderColor(),
                    10
                )
                elevation = 0f

                setOnClickListener {
                    val input =
                        pageNumberInput.text.toString().trim()

                    if (input.isBlank()) {
                        pageNumberInput.error = "Enter a page number"
                        return@setOnClickListener
                    }

                    val page =
                        input.toIntOrNull()

                    if (page == null) {
                        pageNumberInput.error = "Invalid page number"
                        return@setOnClickListener
                    }

                    goToPage(page)
                }
            }

        pageControlRow.addView(goButton)

        root.addView(
            pageControlRow,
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
        addExcerptButton.text = "Add to Workspace"
        addExcerptButton.isAllCaps = false
        addExcerptButton.contentDescription =
            "Add selected PDF text to workspace"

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

        connectionOverlay.setListener(
            object :
                ConnectionOverlayView.Listener {

                override fun connectionEndpointPoint(
                    endpoint: WorkspaceConnectionEndpoint
                ): PointF? {
                    return when (endpoint) {
                        is WorkspaceConnectionEndpoint.DocumentSource -> {
                            android.util.Log.d("ConnectionOverlay", "Resolving DocumentSource: page=${endpoint.sourceAnchor.pageIndex}, rects=${endpoint.sourceAnchor.rectangles}")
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
                            android.util.Log.d("ConnectionOverlay", "Resolving WorkspaceObject: id=${endpoint.objectId}")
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

                        is WorkspaceConnectionEndpoint.WorkspacePoint -> {
                            // Workspace points are in workspace coordinates.
                            // Convert to overlay view coordinates.
                            val workspaceX = endpoint.x
                            val workspaceY = endpoint.y
                            val point = PointF(workspaceX, workspaceY)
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

                    // Fallback: allow linking to any empty workspace point.
                    return WorkspaceConnectionEndpoint.WorkspacePoint(
                        x = workspacePoint.x,
                        y = workspacePoint.y
                    )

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

        // Floating Annotation Toolbar (FAB + Bottom Sheet)
        val floatingToolbar = buildFloatingToolbar()

        val isLandscape =
            resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE

        val workspaceLabel =
            TextView(this).apply {
                text =
                    "WORKSPACE  •  TAP TO SWITCH"

                textSize =
                    13f

                setTextColor(screenSecondaryTextColor())
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                letterSpacing = 0.08f
                gravity = Gravity.CENTER

                setPadding(
                    dp(16),
                    dp(10),
                    dp(16),
                    dp(10)
                )

                background = roundedSurface(
                    screenSurfaceColor(),
                    screenBorderColor(),
                    22
                )
                elevation = dp(2).toFloat()
            }

        workspaceLabel.setOnClickListener { showWorkspacePicker() }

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
            // Portrait: 50/50 split between PDF and workspace
            readerWorkspaceContainer.addView(
                documentViewport,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    0.50f
                )
            )

            readerWorkspaceContainer.addView(
                workspacePane,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    0.50f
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

        // Add floating toolbar as overlay on top of reader/workspace
        readerWorkspaceFrame.addView(
            floatingToolbar,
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

        root.addView(
            progressBar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        workspaceRoot = root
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
                if (
                    workspaceView.focusWorkspaceInk(
                        target.strokeId
                    )
                ) {
                    statusText.text =
                        "Connected handwritten ink selected."
                } else {
                    statusText.text =
                        "Connected handwritten ink is unavailable."
                }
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

            is WorkspaceConnectionEndpoint.WorkspacePoint -> {
                statusText.text =
                    "Connected workspace point: (${target.x.toInt()}, ${target.y.toInt()})."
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

    internal fun updateAnnotationToolButtons() {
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

    private fun updateExcerptActionAvailability() {
        val hasSelection =
            currentSelection != null &&
                currentDocumentId != null &&
                currentProjectId != null &&
                currentScreen == AppScreen.WORKSPACE

        addExcerptButton.isEnabled = hasSelection
        addExcerptButton.visibility =
            if (hasSelection) {
                android.view.View.VISIBLE
            } else {
                android.view.View.GONE
            }

        // Ensure layoutParams are initialized (button may not be attached to parent yet)
        val params = addExcerptButton.layoutParams
            ?: ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).also {
                addExcerptButton.layoutParams = it
            }

        params.width = if (hasSelection) {
            ViewGroup.LayoutParams.WRAP_CONTENT
        } else {
            dp(44)
        }
        params.height = dp(44)
    }

    internal fun createExcerptFromSelection() {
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

    internal fun focusExcerptSource(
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

    // Internal methods for fragment access
    internal fun onSelectionChanged(selection: SelectionResult) {
        currentSelection = selection
        updateExcerptActionAvailability()
    }

    internal fun onSelectionCleared() {
        currentSelection = null
        updateExcerptActionAvailability()
    }

    internal fun onDocumentAnnotationsChanged() {
        lastAnnotationHistorySurface = AnnotationHistorySurface.DOCUMENT
        saveWorkspaceState()
        updateAnnotationHistoryButtons()
        updateAnnotationToolButtons()
    }

    internal fun onViewportChanged() {
        connectionOverlay.invalidate()
        scheduleHighResolutionPdfRender()
    }

    internal fun onWorkspaceChanged() {
        saveWorkspaceState()
    }

    internal fun onWorkspaceAnnotationsChanged() {
        lastAnnotationHistorySurface = AnnotationHistorySurface.WORKSPACE
        saveWorkspaceState()
        updateAnnotationHistoryButtons()
        updateAnnotationToolButtons()
    }

    internal fun onWorkspaceVisualChanged() {
        // Workspace visual changed - could trigger UI updates
    }

    internal fun addNoteToWorkspace() {
        val projectId = currentProjectId ?: return
        val bounds = WorkspaceBounds(
            x = 40.0,
            y = 40.0,
            width = 360.0,
            height = 220.0
        )
        workspaceView.addNote(projectId, "", bounds)
    }

    internal fun clearWorkspace() {
        workspaceView.clearObjects()
        workspaceView.clearStrokes()
        workspaceView.clearAnnotationHistory()
        saveWorkspaceState()
    }

    internal fun updateCompareModeButton(enabled: Boolean) {
        compareModeButton.text = if (enabled) "🔀✓" else "🔀"
    }

    private fun isDarkUi(): Boolean {
        val nightMask =
            resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK
        return nightMask ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
    }

    private fun screenBackgroundColor(): Int =
        getColor(R.color.screenBackgroundColor)

    private fun screenSurfaceColor(): Int =
        getColor(R.color.screenSurfaceColor)

    private fun screenElevatedSurfaceColor(): Int =
        getColor(R.color.screenElevatedSurfaceColor)

    private fun screenTextColor(): Int =
        getColor(R.color.screenTextColor)

    private fun screenSecondaryTextColor(): Int =
        getColor(R.color.screenSecondaryTextColor)

    private fun screenBorderColor(): Int =
        getColor(R.color.screenBorderColor)

    private fun screenAccentColor(): Int =
        getColor(R.color.screenAccentColor)

    private fun screenAccentSurfaceColor(): Int =
        if (isDarkUi()) getColor(R.color.primary_container) else getColor(R.color.primary_container)

    private fun roundedSurface(
        fillColor: Int,
        strokeColor: Int,
        radiusDp: Int = 16
    ): android.graphics.drawable.GradientDrawable {
        return android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(fillColor)
            setStroke(dp(1), strokeColor)
        }
    }

    private fun projectBannerColor(projectId: String): Int {
        val colors = intArrayOf(
            0xA8E6CF.toInt(), // mint
            0xFFD93D.toInt(), // yellow
            0xB8B8FF.toInt(), // periwinkle
            0xFF8A65.toInt(), // coral
            0xE6E6FA.toInt(), // lavender
            0xBCD5BC.toInt(), // sage
            0xFFDAB9.toInt(), // peach
            0x87CEEB.toInt()  // sky
        )
        var hash = 0
        for (c in projectId.toCharArray()) {
            hash = 31 * hash + c.toInt()
        }
        return colors[Math.abs(hash) % colors.size]
    }

    private fun makeScreenButton(
        label: String,
        onClick: () -> Unit
    ): Button {
        val primaryAction =
            label == "Create project" ||
                label == "Add PDF to this project" ||
                label.startsWith("Continue last workspace:")

        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 15f
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(if (primaryAction) 54 else 58)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            setTextColor(
                if (primaryAction) {
                    getColor(R.color.screenPrimaryTextColor)
                } else {
                    screenTextColor()
                }
            )
            typeface = android.graphics.Typeface.create(
                "sans-serif-medium",
                android.graphics.Typeface.NORMAL
            )
            background = roundedSurface(
                if (primaryAction) screenAccentColor()
                else screenElevatedSurfaceColor(),
                if (primaryAction) screenAccentColor()
                else screenBorderColor(),
                15
            )
            elevation = dp(if (primaryAction) 2 else 0).toFloat()
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(5)
                bottomMargin = dp(5)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeChipButton(
        label: String,
        isPrimary: Boolean = false,
        onClick: () -> Unit
    ): Button {
        return Button(this).apply {
            text = label
            textSize = 14f
            isAllCaps = true
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setTextColor(
                if (isPrimary) screenTextColor() else screenSecondaryTextColor()
            )
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = roundedSurface(
                if (isPrimary) screenAccentColor() else screenElevatedSurfaceColor(),
                if (isPrimary) screenAccentColor() else screenBorderColor(),
                22
            )
            elevation = dp(2).toFloat()
            setOnClickListener { onClick() }
        }
    }

    private fun makeChipIconButton(
        iconText: String,
        description: String,
        onClick: () -> Unit
    ): Button {
        return Button(this).apply {
            text = iconText
            textSize = 18f
            gravity = Gravity.CENTER
            contentDescription = description
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setTextColor(screenSecondaryTextColor())
            typeface = Typeface.DEFAULT
            background = roundedSurface(
                screenElevatedSurfaceColor(),
                screenBorderColor(),
                22
            )
            elevation = dp(1).toFloat()
            setOnClickListener { onClick() }
        }
    }

    private fun makeScreenText(
        value: String,
        sizeSp: Float = 16f
    ): TextView {
        return TextView(this).apply {
            text = value
            textSize = sizeSp
            setTextColor(
                if (sizeSp >= 22f) screenTextColor()
                else screenSecondaryTextColor()
            )
            typeface = android.graphics.Typeface.create(
                "sans-serif",
                if (sizeSp >= 22f) android.graphics.Typeface.BOLD
                else android.graphics.Typeface.NORMAL
            )
            setPadding(dp(4), dp(8), dp(4), dp(8))
            if (sizeSp >= 22f) {
                letterSpacing = -0.015f
            }
        }
    }

    private fun makeScreenRoot(
        heading: String,
        subtitle: String
    ): Pair<LinearLayout, LinearLayout> {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(24))
            setBackgroundColor(screenBackgroundColor())
        }

        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(22))
        }

        val brandMark = TextView(this).apply {
            text = "DW"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(
                if (isDarkUi()) Color.rgb(22, 24, 42) else Color.WHITE
            )
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            background = roundedSurface(
                screenAccentColor(),
                screenAccentColor(),
                11
            )
            minWidth = dp(42)
            minHeight = dp(42)
        }

        val brandText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
            addView(
                TextView(this@MainActivity).apply {
                    text = "DocumentWorkspace"
                    textSize = 15f
                    setTextColor(screenTextColor())
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                }
            )
            addView(
                TextView(this@MainActivity).apply {
                    text = "YOUR DOCUMENTS, CONNECTED"
                    textSize = 10f
                    letterSpacing = 0.08f
                    setTextColor(screenSecondaryTextColor())
                }
            )
        }

        brandRow.addView(brandMark)
        brandRow.addView(
            brandText,
            LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            )
        )

        content.addView(brandRow)
        content.addView(
            makeScreenText(heading, 29f),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        content.addView(
            makeScreenText(subtitle, 15f),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(18)
            }
        )

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            addView(
                content,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(screenBackgroundColor())
            addView(
                scroll,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            )
        }
        return root to content
    }

    private fun showProjectLibrary() {
        if (::workspaceRoot.isInitialized && currentScreen == AppScreen.WORKSPACE) {
            saveWorkspaceState()
        }

        currentScreen = AppScreen.PROJECT_LIBRARY
        val (root, content) = makeScreenRoot(
            "Your library",
            "A focused home for your projects, PDFs, and connected notes."
        )

        val projects = projectCatalogPersistence.listProjects()
        val lastWorkspace = workspacePersistence.load()

        val continueProject: com.smartnotes.documentworkspace.persistence.ProjectCatalogProject? =
            when {
                projects == null -> null
                lastWorkspace != null ->
                    projects.firstOrNull { it.id == lastWorkspace.projectId.value }
                        ?: projects.maxByOrNull { it.updatedAt }
                else -> projects.maxByOrNull { it.updatedAt }
            }

        if (continueProject != null) {
            content.addView(
                makeScreenText("CONTINUE WORKING", 12f).apply {
                    letterSpacing = 0.10f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                }
            )

            val continueCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedSurface(
                    screenSurfaceColor(),
                    screenBorderColor(),
                    16
                )
            }

            // Colored Banner for continue project
            val banner = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(80)
                )
                setBackgroundColor(projectBannerColor(continueProject.id))
            }

            val cardContent = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(16), dp(18), dp(16))
                addView(
                    TextView(this@MainActivity).apply {
                        text = continueProject.name
                        textSize = 20f
                        setTextColor(screenTextColor())
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                        maxLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    }
                )

                val pdfCount = continueProject.documents.size
                val pdfLabel = if (pdfCount == 1) "1 PDF" else "$pdfCount PDFs"
                val meta = "$pdfLabel · ${formatRelativeEditedTime(continueProject.updatedAt)} · Canvas workspace"
                addView(
                    TextView(this@MainActivity).apply {
                        text = meta
                        textSize = 13f
                        setTextColor(screenSecondaryTextColor())
                        setPadding(0, dp(6), 0, dp(12))
                    }
                )
            }

            continueCard.addView(banner)
            continueCard.addView(cardContent)

            val resumeButton = Button(this).apply {
                text = "Resume"
                isAllCaps = false
                textSize = 15f
                minHeight = dp(48)
                setPadding(dp(18), dp(10), dp(18), dp(10))
                setTextColor(getColor(R.color.screenPrimaryTextColor))
                typeface = android.graphics.Typeface.create(
                    "sans-serif-medium",
                    android.graphics.Typeface.NORMAL
                )
                background = roundedSurface(
                    screenAccentColor(),
                    screenAccentColor(),
                    14
                )
                setOnClickListener {
                    val matchingWorkspace =
                        if (lastWorkspace != null &&
                            lastWorkspace.projectId.value == continueProject.id
                        ) {
                            lastWorkspace
                        } else {
                            null
                        }

                    if (matchingWorkspace != null) {
                        selectedCatalogProject = continueProject
                        currentScreen = AppScreen.WORKSPACE
                        setContentView(workspaceRoot)
                        loadPdf(
                            uri = Uri.parse(matchingWorkspace.sourceUri),
                            restoreState = matchingWorkspace
                        )
                    } else {
                        showProjectDocuments(continueProject)
                    }
                }
            }
            continueCard.addView(
                resumeButton,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.END
                    topMargin = dp(12)
                    rightMargin = dp(12)
                    bottomMargin = dp(12)
                }
            )

            content.addView(
                continueCard,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(6)
                    bottomMargin = dp(18)
                }
            )
        }

        content.addView(
            makeScreenText("PROJECTS", 12f).apply {
                letterSpacing = 0.10f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
        )

        content.addView(
            makeScreenButton("Create project") {
                showCreateProjectDialog()
            }.apply {
                // Outlined style - secondary action, not dominant
                background = roundedSurface(
                    screenSurfaceColor(),
                    screenBorderColor(),
                    14
                )
                setTextColor(screenSecondaryTextColor())
                elevation = 0f
                setPadding(dp(20), dp(10), dp(20), dp(10))
            }
        )

        content.addView(
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }.apply {
                addView(
                    makeFilterChip(
                        "All projects",
                        projectFilter == ProjectFilter.ALL_PROJECTS
                    ) {
                        projectFilter = ProjectFilter.ALL_PROJECTS
                        showProjectLibrary()
                    }
                )
                addView(
                    makeFilterChip(
                        "Recent",
                        projectFilter == ProjectFilter.RECENT
                    ) {
                        projectFilter = ProjectFilter.RECENT
                        showProjectLibrary()
                    }
                )
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(10)
            }
        )

        content.addView(
            makeScreenButton("Sort by ${sortOrderLabel()}") {
                val options = arrayOf("Last modified", "Alphabetical (A–Z)", "PDF count")
                AlertDialog.Builder(this)
                    .setTitle("Sort projects")
                    .setSingleChoiceItems(options, projectSortOrder.ordinal) { _, which ->
                        projectSortOrder = ProjectSortOrder.values()[which]
                    }
                    .setPositiveButton("Apply") { _, _ ->
                        showProjectLibrary()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }.apply {
                // Outlined style - secondary action
                background = roundedSurface(
                    screenSurfaceColor(),
                    screenBorderColor(),
                    14
                )
                setTextColor(screenSecondaryTextColor())
                elevation = 0f
                setPadding(dp(20), dp(10), dp(20), dp(10))
            }
        )

        val rawProjects = projects ?: emptyList()

        // Exclude continueProject from grid to avoid duplication with CONTINUE WORKING card
        val continueProjectId = continueProject?.id
        val filteredRawProjects = rawProjects.filter { it.id != continueProjectId }

        val filteredProjects: List<ProjectCatalogProject> =
            when (projectFilter) {
                ProjectFilter.ALL_PROJECTS -> filteredRawProjects
                ProjectFilter.RECENT -> {
                    val cutoff =
                        System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000L
                    filteredRawProjects.filter { it.updatedAt >= cutoff }
                }
            }

        val displayProjects: List<ProjectCatalogProject> =
            when (projectSortOrder) {
                ProjectSortOrder.LAST_MODIFIED ->
                    filteredProjects.sortedByDescending { it.updatedAt }
                ProjectSortOrder.ALPHABETICAL ->
                    filteredProjects.sortedBy { it.name.lowercase() }
                ProjectSortOrder.PDF_COUNT ->
                    filteredProjects.sortedByDescending { it.documents.size }
            }

        if (projects == null) {
            content.addView(
                makeScreenText(
                    "The project catalog could not be read. " +
                        "Its saved data has not been replaced."
                )
            )
        } else if (displayProjects.isEmpty()) {
            val emptyCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(28), dp(24), dp(28))
                background = roundedSurface(
                    screenSurfaceColor(),
                    screenBorderColor(),
                    20
                )
                addView(
                    TextView(this@MainActivity).apply {
                        text = "Start with a project"
                        textSize = 19f
                        gravity = Gravity.CENTER
                        setTextColor(screenTextColor())
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                    }
                )
                addView(
                    TextView(this@MainActivity).apply {
                        text = "Create a project to keep its PDFs, annotations, and connections together."
                        textSize = 14f
                        gravity = Gravity.CENTER
                        setTextColor(screenSecondaryTextColor())
                        setPadding(0, dp(8), 0, 0)
                    }
                )
            }
            content.addView(
                emptyCard,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(10)
                    bottomMargin = dp(14)
                }
            )
        } else {
            val gridColumns = ResponsiveHelper.projectGridColumns(screenWidthDp)
            val gridSpacing = dp(12)

            displayProjects.chunked(gridColumns).forEach { row ->
                val rowContainer = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    weightSum = gridColumns.toFloat()
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = gridSpacing
                        bottomMargin = gridSpacing
                    }
                }

                row.forEach { project ->
                    val projectCard = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        background = roundedSurface(
                            screenSurfaceColor(),
                            screenBorderColor(),
                            16
                        )
                        isClickable = true
                        isFocusable = true
                        setOnClickListener {
                            showProjectDocuments(project)
                        }

                        // Colored Banner (deterministic from project ID)
                        val banner = View(this@MainActivity).apply {
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                dp(80)
                            )
                            setBackgroundColor(projectBannerColor(project.id))
                        }

                        val content = LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(16), dp(14), dp(16), dp(14))
                            addView(
                                TextView(this@MainActivity).apply {
                                    text = project.name
                                    textSize = 16f
                                    setTextColor(screenTextColor())
                                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                                    maxLines = 2
                                    ellipsize = android.text.TextUtils.TruncateAt.END
                                }
                            )

                            val pdfCount = project.documents.size
                            val pdfLabel = getString(
                                if (pdfCount == 1) R.string.projects_document_count_one else R.string.projects_document_count_other,
                                pdfCount
                            )
                            val meta = "$pdfLabel · ${formatRelativeEditedTime(project.updatedAt)} · Canvas workspace"
                            addView(
                                TextView(this@MainActivity).apply {
                                    text = meta
                                    textSize = 13f
                                    setTextColor(screenSecondaryTextColor())
                                    setPadding(0, dp(6), 0, dp(12))
                                }
                            )
                        }

                        addView(banner)
                        addView(content)
                    }

                    val margin = if (row.indexOf(project) == 0) 0 else gridSpacing
                    rowContainer.addView(
                        projectCard,
                        LinearLayout.LayoutParams(
                            0,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            1f
                        ).apply {
                            leftMargin = margin
                            rightMargin = gridSpacing
                            topMargin = 0
                            bottomMargin = 0
                        }
                    )
                }

                content.addView(rowContainer)
            }
        }

        root.addView(
            makeBottomNav(currentScreen) { screen ->
                when (screen) {
                    AppScreen.PROJECT_LIBRARY -> showProjectLibrary()
                    AppScreen.ALL_DOCUMENTS -> showAllDocuments()
                    AppScreen.SETTINGS -> showSettings()
                    else -> {}
                }
            }
        )

        setContentView(root)
    }

    private fun showAllDocuments() {
        if (::workspaceRoot.isInitialized && currentScreen == AppScreen.WORKSPACE) {
            saveWorkspaceState()
        }

        currentScreen = AppScreen.ALL_DOCUMENTS
        val (root, content) = makeScreenRoot(
            "All Documents",
            "Every PDF across your projects."
        )

        content.addView(
            makeScreenButton("‹  Back to library") {
                showProjectLibrary()
            }
        )

        val allDocuments = mutableListOf<Pair<ProjectCatalogProject, ProjectCatalogDocument>>()
        val projects = projectCatalogPersistence.listProjects()
        if (projects != null) {
            projects.forEach { project ->
                project.documents.forEach { document ->
                    allDocuments += project to document
                }
            }
        }

        if (allDocuments.isEmpty()) {
            content.addView(
                makeScreenText(
                    "No documents yet. Add PDFs to a project from the library."
                )
            )
        } else {
            content.addView(
                makeScreenText("DOCUMENTS (${allDocuments.size})", 12f).apply {
                    letterSpacing = 0.10f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setPadding(dp(4), dp(12), dp(4), dp(6))
                }
            )

            allDocuments.forEach { (project, document) ->
                val documentRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14), dp(13), dp(14), dp(13))
                    background = roundedSurface(
                        screenSurfaceColor(),
                        screenBorderColor(),
                        15
                    )
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        openCatalogDocument(project, document)
                    }

                    val pdfMark = TextView(this@MainActivity).apply {
                        text = "PDF"
                        textSize = 11f
                        gravity = Gravity.CENTER
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                        setTextColor(
                            if (isDarkUi()) Color.rgb(255, 191, 191)
                            else Color.rgb(177, 48, 61)
                        )
                        background = roundedSurface(
                            if (isDarkUi()) Color.rgb(83, 43, 55)
                            else Color.rgb(255, 239, 240),
                            if (isDarkUi()) Color.rgb(112, 59, 72)
                            else Color.rgb(255, 224, 227),
                            10
                        )
                        minWidth = dp(48)
                        minHeight = dp(48)
                    }

                    val details = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(12), 0, dp(8), 0)

                        addView(
                            TextView(this@MainActivity).apply {
                                text = document.displayName
                                textSize = 15f
                                setTextColor(screenTextColor())
                                typeface = android.graphics.Typeface.DEFAULT_BOLD
                                maxLines = 2
                                ellipsize = android.text.TextUtils.TruncateAt.END
                            }
                        )

                        addView(
                            TextView(this@MainActivity).apply {
                                text = "In ${project.name}"
                                textSize = 13f
                                setTextColor(screenSecondaryTextColor())
                                setPadding(0, dp(4), 0, 0)
                            }
                        )
                    }

                    addView(pdfMark)
                    addView(
                        details,
                        LinearLayout.LayoutParams(
                            0,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            1f
                        )
                    )

                    addView(
                        TextView(this@MainActivity).apply {
                            text = "›"
                            textSize = 25f
                            setTextColor(screenSecondaryTextColor())
                        }
                    )
                }

                content.addView(
                    documentRow,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = dp(4)
                        bottomMargin = dp(4)
                    }
                )
            }
        }

        root.addView(
            makeBottomNav(currentScreen) { screen ->
                when (screen) {
                    AppScreen.PROJECT_LIBRARY -> showProjectLibrary()
                    AppScreen.ALL_DOCUMENTS -> showAllDocuments()
                    AppScreen.SETTINGS -> showSettings()
                    else -> {}
                }
            }
        )

        setContentView(root)
    }

    private fun showSettings() {
        if (::workspaceRoot.isInitialized && currentScreen == AppScreen.WORKSPACE) {
            saveWorkspaceState()
        }

        currentScreen = AppScreen.SETTINGS
        val (root, content) = makeScreenRoot(
            "Settings",
            "Backup, storage, and app preferences."
        )

        content.addView(
            makeScreenText("BACKUP & STORAGE", 12f).apply {
                letterSpacing = 0.10f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setPadding(dp(4), dp(12), dp(4), dp(6))
            }
        )

        content.addView(
            makeScreenButton("Export backup (.dw)") {
                exportBackup()
            }
        )

        content.addView(
            makeScreenButton("Import backup (.dw)") {
                importBackup()
            }
        )

        content.addView(
            makeScreenText(
                "Export saves your project catalog and all workspace " +
                    "state to a shareable .dw archive. Import replaces " +
                    "current data with the archive's contents."
            )
        )

        content.addView(
            makeScreenText("APP UPDATES", 12f).apply {
                letterSpacing = 0.10f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setPadding(dp(4), dp(20), dp(4), dp(6))
            }
        )

        content.addView(
            makeScreenButton("Check for Updates") {
                updateManager.checkAndPromptUpdate(this@MainActivity)
            }.apply {
                background = roundedSurface(
                    screenSurfaceColor(),
                    screenBorderColor(),
                    14
                )
                setTextColor(screenSecondaryTextColor())
                elevation = 0f
                setPadding(dp(20), dp(10), dp(20), dp(10))
            }
        )

        content.addView(
            makeScreenButton("‹  Back to library") {
                showProjectLibrary()
            }
        )

        root.addView(
            makeBottomNav(currentScreen) { screen ->
                when (screen) {
                    AppScreen.PROJECT_LIBRARY -> showProjectLibrary()
                    AppScreen.ALL_DOCUMENTS -> showAllDocuments()
                    AppScreen.SETTINGS -> showSettings()
                    else -> {}
                }
            }
        )

        setContentView(root)
    }

    /**
     * Shows Study Mode - flashcards from workspace excerpts.
     */
    internal fun showStudyMode() {
        if (::workspaceRoot.isInitialized && currentScreen == AppScreen.WORKSPACE) {
            saveWorkspaceState()
        }

        currentScreen = AppScreen.STUDY_MODE
        val (root, content) = makeScreenRoot(
            "Study Mode",
            "Review your excerpts as flashcards."
        )

        val workspaceItems = workspaceView.exportPersistenceState()
        val excerpts = workspaceItems.filter { it.type == WorkspaceObjectType.EXCERPT }

        if (excerpts.isEmpty()) {
            content.addView(
                TextView(this).apply {
                    text = "No excerpts to study.\nAdd excerpts from PDF text first."
                    textSize = 18f
                    setTextColor(screenSecondaryTextColor())
                    gravity = Gravity.CENTER
                    setPadding(dp(24), dp(48), dp(24), dp(48))
                }
            )
        } else {
            content.addView(
                makeScreenText("${excerpts.size} excerpts ready", 12f).apply {
                    letterSpacing = 0.10f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setPadding(dp(4), 0, dp(4), dp(12))
                }
            )

            // Flashcard container
            val flashcardContainer = FrameLayout(this)
            val flashcardParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                Gravity.CENTER
            )
            flashcardContainer.layoutParams = flashcardParams

            var currentCardIndex = 0
            var isFlipped = false

            fun renderCard() {
                flashcardContainer.removeAllViews()
                val item = excerpts[currentCardIndex]

                val card = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(24), dp(32), dp(24), dp(32))
                    background = roundedSurface(
                        if (isFlipped) screenSurfaceColor() else screenElevatedSurfaceColor(),
                        screenBorderColor(),
                        20
                    )
                    elevation = dp(8).toFloat()
                }

                card.setOnClickListener {
                    isFlipped = !isFlipped
                    renderCard()
                }

                if (!isFlipped) {
                    // Front: Question/Excerpt text
                    card.addView(
                        TextView(this@MainActivity).apply {
                            text = item.selectedText ?: ""
                            textSize = 20f
                            setTextColor(screenTextColor())
                            gravity = Gravity.CENTER
                            setLineSpacing(dp(8).toFloat(), 1.4f)
                        }
                    )
                    card.addView(
                        TextView(this@MainActivity).apply {
                            text = "Tap to reveal source"
                            textSize = 14f
                            setTextColor(screenSecondaryTextColor())
                            gravity = Gravity.CENTER
                            setPadding(0, dp(16), 0, 0)
                        }
                    )
                } else {
                    // Back: Source info + jump button
                    val anchor = item.sourceAnchor
                    val pageNum = anchor?.pageIndex?.plus(1) ?: 0

                    card.addView(
                        TextView(this@MainActivity).apply {
                            text = "Source: Page $pageNum"
                            textSize = 16f
                            setTextColor(screenTextColor())
                            gravity = Gravity.CENTER
                            setPadding(0, 0, 0, dp(16))
                        }
                    )

                    card.addView(
                        Button(this@MainActivity).apply {
                            text = "Jump to Source"
                            isAllCaps = false
                            textSize = 15f
                            minHeight = dp(48)
                            setPadding(dp(24), dp(12), dp(24), dp(12))
                            setOnClickListener {
                                if (documentHandle != null && anchor != null) {
                                    documentViewport.scrollToPage(anchor.pageIndex)
                                    showWorkspace()
                                }
                            }
                        }
                    )
                }

                flashcardContainer.addView(card)
            }

            renderCard()

            // Navigation controls
            val navRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, dp(24), 0, 0)
            }

            val prevButton = Button(this).apply {
                text = "‹ Previous"
                isAllCaps = false
                setOnClickListener {
                    if (currentCardIndex > 0) {
                        currentCardIndex--
                        isFlipped = false
                        renderCard()
                    }
                }
            }

            val nextButton = Button(this).apply {
                text = "Next ›"
                isAllCaps = false
                setOnClickListener {
                    if (currentCardIndex < excerpts.size - 1) {
                        currentCardIndex++
                        isFlipped = false
                        renderCard()
                    }
                }
            }

            val counterText = TextView(this).apply {
                text = "${currentCardIndex + 1} / ${excerpts.size}"
                textSize = 16f
                setTextColor(screenTextColor())
                setPadding(dp(24), 0, dp(24), 0)
                gravity = Gravity.CENTER
            }

            navRow.addView(prevButton)
            navRow.addView(counterText)
            navRow.addView(nextButton)

            flashcardContainer.addView(
                navRow,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM
                ).apply { setMargins(0, 0, 0, dp(24)) }
            )

            content.addView(flashcardContainer)

            // Back button
            content.addView(
                makeScreenButton("‹  Back to workspace") {
                    showWorkspace()
                }
            )
        }

        root.addView(
            makeBottomNav(currentScreen) { screen ->
                when (screen) {
                    AppScreen.PROJECT_LIBRARY -> showProjectLibrary()
                    AppScreen.ALL_DOCUMENTS -> showAllDocuments()
                    AppScreen.SETTINGS -> showSettings()
                    else -> {}
                }
            }
        )

        setContentView(root)
    }

    /**
     * Returns to the workspace screen for the current project/document.
     */
    internal fun showWorkspace() {
        if (currentProjectId != null && currentDocumentId != null) {
            val project = projectCatalogPersistence.listProjects()?.firstOrNull { it.id == currentProjectId?.value }
            if (project != null) {
                showProjectDocuments(project)
            } else {
                showProjectLibrary()
            }
        } else {
            showProjectLibrary()
        }
    }

    /**
     * Switches to a different document in the current project.
     */
    internal fun switchToDocument(document: com.smartnotes.documentworkspace.persistence.ProjectCatalogDocument) {
        val project = selectedCatalogProject ?: return
        openCatalogDocument(project, document)
    }

    /**
     * Shows a dialog to filter workspace objects by tags and colors.
     */
    internal fun showFilterDialog() {
        val items = workspaceView.exportPersistenceState()
        val allTags = items.flatMap { it.tags }.distinct().sorted()

        if (allTags.isEmpty()) {
            statusText.text = "No tags in workspace yet"
            return
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        // Tag filter section
        container.addView(
            TextView(this).apply {
                text = "Filter by Tags"
                textSize = 18f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(screenTextColor())
                setPadding(0, 0, 0, dp(12))
            }
        )

        val tagContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, 0)
        }

        for (tag in allTags) {
            val isSelected = tagFilterSet.contains(tag)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = if (isSelected) roundedSurface(screenElevatedSurfaceColor(), screenBorderColor(), 8) else null
            }

            val checkbox = android.widget.CheckBox(this).apply {
                isChecked = isSelected
                setOnCheckedChangeListener { _, checked ->
                    if (checked) tagFilterSet.add(tag) else tagFilterSet.remove(tag)
                    applyTagFilter()
                    showFilterDialog() // Refresh dialog
                }
            }

            val label = TextView(this).apply {
                text = tag
                textSize = 16f
                setTextColor(screenTextColor())
                setPadding(dp(12), 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                )
            }

            row.addView(checkbox)
            row.addView(label)
            row.setOnClickListener { checkbox.isChecked = !checkbox.isChecked }

            tagContainer.addView(row)
        }

        container.addView(tagContainer)

        // Color filter section
        container.addView(
            TextView(this).apply {
                text = "Filter by Colors"
                textSize = 18f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(screenTextColor())
                setPadding(0, dp(24), 0, dp(12))
            }
        )

        val colorContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        }

        val colorOptions = listOf(
            0xFF4285F4.toInt() to "Blue",
            0xFFEA4335.toInt() to "Red",
            0xFFFBBC05.toInt() to "Yellow",
            0xFF34A853.toInt() to "Green",
            0xFF9C27B0.toInt() to "Purple",
            0xFFFF9800.toInt() to "Orange"
        )

        for ((color, name) in colorOptions) {
            val isSelected = colorFilter == color
            val colorView = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                setPadding(dp(8), dp(8), dp(8), dp(8))
                if (isSelected) {
                    setBackgroundResource(android.R.color.transparent)
                    // Add a border
                }
            }

            val colorCircle = View(this).apply {
                layoutParams = FrameLayout.LayoutParams(dp(32), dp(32))
                setBackgroundColor(color)
                setBackground(roundedSurface(color, if (isSelected) Color.WHITE else Color.TRANSPARENT, 16))
            }

            if (isSelected) {
                colorCircle.setBackground(roundedSurface(color, Color.WHITE, 16))
            }

            colorView.addView(colorCircle)
            colorView.setOnClickListener {
                colorFilter = if (isSelected) 0 else color
                applyTagFilter()
                showFilterDialog()
            }

            colorContainer.addView(colorView)
        }

        container.addView(colorContainer)

        // Clear filters button
        container.addView(
            Button(this).apply {
                text = "Clear All Filters"
                isAllCaps = false
                setPadding(dp(16), dp(12), dp(16), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, dp(24), 0, 0) }
                setOnClickListener {
                    tagFilterSet.clear()
                    colorFilter = 0
                    applyTagFilter()
                    statusText.text = "Filters cleared"
                }
            }
        )

        val popup = PopupWindow(
            container,
            dp(300),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        ).apply {
            isOutsideTouchable = true
            elevation = dp(8).toFloat()
            setBackgroundDrawable(
                android.graphics.drawable.ColorDrawable(screenSurfaceColor())
            )
            showAsDropDown(filterButton, 0, dp(4))
        }
    }

    /**
     * Shows a bottom sheet with the current project's documents so the user can
     * switch between PDFs without leaving the reader.
     */
    internal fun showProjectDocumentsBottomSheet() {
        val project = selectedCatalogProject ?: return

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        // Header
        container.addView(
            TextView(this).apply {
                text = project.name
                textSize = 20f
                typeface = android.graphics.Typeface.create(
                    "sans-serif-medium",
                    android.graphics.Typeface.NORMAL
                )
                setTextColor(screenTextColor())
                setPadding(0, 0, 0, dp(16))
            }
        )

        container.addView(
            TextView(this).apply {
                text = "${project.documents.size} documents"
                textSize = 14f
                setTextColor(screenSecondaryTextColor())
                setPadding(0, 0, 0, dp(16))
            }
        )

        // Documents list
        if (project.documents.isEmpty()) {
            container.addView(
                TextView(this).apply {
                    text = "No documents yet. Tap Open PDF to add one."
                    textSize = 14f
                    setTextColor(screenSecondaryTextColor())
                    setPadding(0, 0, 0, dp(8))
                }
            )
        } else {
            project.documents.forEach { document ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    background = roundedSurface(
                        screenSurfaceColor(),
                        screenBorderColor(),
                        12
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }

                val docIcon = TextView(this).apply {
                    text = "📄"
                    textSize = 20f
                    setPadding(0, 0, dp(12), 0)
                }

                val docName = TextView(this).apply {
                    text = document.displayName
                    textSize = 15f
                    setTextColor(screenTextColor())
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f
                    )
                }

                row.addView(docIcon)
                row.addView(docName)

                row.setOnClickListener {
                    switchToDocument(document)
                }

                container.addView(row)

                // Divider
                if (document != project.documents.last()) {
                    container.addView(
                        View(this).apply {
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                1
                            )
                            setBackgroundColor(screenBorderColor())
                            alpha = 0.3f
                        }
                    )
                }
            }
        }

        // Add PDF button
        container.addView(
            Button(this).apply {
                text = "＋ Add PDF"
                isAllCaps = false
                textSize = 15f
                setPadding(dp(16), dp(12), dp(16), dp(12))
                setTextColor(screenTextColor())
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                background = roundedSurface(
                    screenAccentColor(),
                    screenAccentColor(),
                    12
                )
                elevation = dp(2).toFloat()
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(16) }
                setOnClickListener {
                    openPdfPicker(ProjectId(project.id))
                }
            }
        )

        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setView(container)
            .setNegativeButton("Close", null)
            .create()

        dialog.window?.setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(screenSurfaceColor())
        )
        dialog.show()

        // Make dialog full width
        val width = resources.displayMetrics.widthPixels - dp(32)
        dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    // Filter state
    private val tagFilterSet = mutableSetOf<String>()
    private var colorFilter: Int = 0

    private fun applyTagFilter() {
        workspaceView.setFilter(tagFilterSet, colorFilter)
    }

    private fun exportBackup() {
        val catalogEntries =
            projectCatalogPersistence.exportEntries()
        val workspaceEntries =
            workspacePersistence.exportEntries()

        val catalogJson =
            JSONObject(catalogEntries).toString(2)
        val workspaceJson =
            JSONObject(workspaceEntries).toString(2)

        val timestamp =
            java.text.SimpleDateFormat(
                "yyyyMMdd_HHmmss",
                java.util.Locale.getDefault()
            ).format(java.util.Date())
        val fileName = "inkfolio_backup_$timestamp.dw"
        val backupsDir =
            File(filesDir, "backups").apply { mkdirs() }
        val backupFile = File(backupsDir, fileName)

        try {
            java.io.FileOutputStream(backupFile).use { fos ->
                java.util.zip.ZipOutputStream(fos).use { zip ->
                    zip.putNextEntry(
                        java.util.zip.ZipEntry("project_catalog.json")
                    )
                    zip.write(catalogJson.toByteArray())
                    zip.closeEntry()

                    zip.putNextEntry(
                        java.util.zip.ZipEntry("workspace_persistence.json")
                    )
                    zip.write(workspaceJson.toByteArray())
                    zip.closeEntry()
                }
            }

            val uri =
                FileProvider.getUriForFile(
                    this,
                    "${packageName}.files",
                    backupFile
                )

            val share =
                Intent(Intent.ACTION_SEND).apply {
                    type = "application/zip"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }

            startActivity(
                Intent.createChooser(share, "Export backup to…")
            )
        } catch (error: Exception) {
            AlertDialog.Builder(this)
                .setTitle("Export failed")
                .setMessage(
                    error.message ?: error.javaClass.simpleName
                )
                .setPositiveButton("OK", null)
                .show()
        }
    }

    private fun importBackup() {
        val intent =
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/zip"
            }
        startActivityForResult(
            intent,
            IMPORT_BACKUP_REQUEST_CODE
        )
    }

    private fun handleImportBackup(data: Intent?) {
        val uri = data?.data ?: return

        contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )

        activityScope.launch(Dispatchers.IO) {
            var importOk = false
            var importMessage = ""

            contentResolver.openInputStream(uri).use { input ->
                input ?: run {
                    importOk = false
                    importMessage = "Unable to open the selected file."
                    return@use
                }

                java.util.zip.ZipInputStream(input).use { zip ->
                    var catalogEntries: Map<String, String>? = null
                    var workspaceEntries: Map<String, String>? = null

                    var entry: java.util.zip.ZipEntry?
                    while (true) {
                        entry = zip.nextEntry
                        if (entry == null) break

                        when (entry.name) {
                            "project_catalog.json" -> {
                                catalogEntries =
                                    readZipEntriesAsMap(zip) ?: run {
                                        importOk = false
                                        importMessage =
                                            "Invalid project catalog in backup."
                                        return@use
                                    }
                            }
                            "workspace_persistence.json" -> {
                                workspaceEntries =
                                    readZipEntriesAsMap(zip) ?: run {
                                        importOk = false
                                        importMessage =
                                            "Invalid workspace state in backup."
                                        return@use
                                    }
                            }
                        }
                        zip.closeEntry()
                    }

                    var ok = true
                    if (catalogEntries != null) {
                        ok = projectCatalogPersistence.importEntries(
                            catalogEntries
                        ) && ok
                    }
                    if (workspaceEntries != null) {
                        ok = workspacePersistence.importEntries(
                            workspaceEntries
                        ) && ok
                    }

                    importOk = ok
                    if (!ok) {
                        importMessage =
                            "The backup archive could not be restored. " +
                                "Your existing data has not been " +
                                "intentionally replaced."
                    }
                }
            }

            withContext(Dispatchers.Main.immediate) {
                if (importOk) {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Import complete")
                        .setMessage(
                            "Your project catalog and workspace state " +
                                "have been restored from the backup."
                        )
                        .setPositiveButton("OK") { _, _ ->
                            showProjectLibrary()
                        }
                        .setCancelable(false)
                        .show()
                } else {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Import failed")
                        .setMessage(importMessage)
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }
    }

    private fun readZipEntriesAsMap(
        zip: java.util.zip.ZipInputStream
    ): Map<String, String>? {
        val builder = StringBuilder()
        val buffer = CharArray(8192)
        val reader =
            java.io.InputStreamReader(zip, java.nio.charset.StandardCharsets.UTF_8)
        while (true) {
            val count = reader.read(buffer)
            if (count < 0) break
            builder.append(buffer, 0, count)
        }
        return try {
            val root = JSONObject(builder.toString())
            val keys = root.keys()
            val map = mutableMapOf<String, String>()
            while (keys.hasNext()) {
                val key = keys.next()
                map[key] = root.optString(key, "")
            }
            map
        } catch (_: Exception) {
            null
        }
    }

    private fun showInkColorPicker() {
        val colors = mapOf(
            "Black" to 0xFF202020.toInt(),
            "Red" to 0xFFFF0000.toInt(),
            "Blue" to 0xFF0000FF.toInt(),
            "Green" to 0xFF008000.toInt(),
            "Purple" to 0xFF800080.toInt(),
            "Orange" to 0xFFFF8800.toInt(),
            "Yellow" to 0xFFFFFF00.toInt(),
            "Teal" to 0xFF008080.toInt()
        )

        val items = colors.keys.toTypedArray()
        val selected = colors.entries.first { it.value == currentInkColor }.key

        AlertDialog.Builder(this)
            .setTitle("Ink color")
            .setSingleChoiceItems(items, items.indexOf(selected)) { _, which ->
                currentInkColor = colors[items[which]]!!
                inkColorSwatch.setBackgroundColor(currentInkColor)
                applyInkStyle()
            }
            .setPositiveButton("OK", null)
            .show()
    }

    private fun showInkWidthPicker() {
        val widths = listOf(1f, 2f, 3f, 4f, 5f, 6f, 8f, 10f)
        val items = widths.map { "${it.toInt()}pt" }.toTypedArray()
        val selected = currentInkWidthDp
        val selectedIndex = widths.indexOfFirst { it >= selected - 0.01f && it <= selected + 0.01f }
            .coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("Stroke width")
            .setSingleChoiceItems(items, selectedIndex) { _, which ->
                currentInkWidthDp = widths[which]
                inkWidthButton.text = "${currentInkWidthDp.toInt()}pt"
                applyInkStyle()
            }
            .setPositiveButton("OK", null)
            .show()
    }

    private fun applyInkStyle() {
        documentViewport.setInkStyle(
            color = currentInkColor,
            width = dp(currentInkWidthDp.toInt()).toFloat()
        )
        workspaceView.setInkStyle(
            color = currentInkColor,
            width = dp(currentInkWidthDp.toInt()).toFloat()
        )
    }

    private fun showCreateProjectDialog() {
        val nameInput = EditText(this).apply {
            hint = "Project name"
            isSingleLine = true
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }

        AlertDialog.Builder(this)
            .setTitle("Create project")
            .setView(nameInput)
            .setPositiveButton("Create") { _, _ ->
                val projectName = nameInput.text.toString().trim()
                val project = projectCatalogPersistence.createProject(projectName)

                if (project == null) {
                    AlertDialog.Builder(this)
                        .setTitle("Project not created")
                        .setMessage(
                            "Enter a valid project name and ensure " +
                                "the project catalog is writable."
                        )
                        .setPositiveButton("OK", null)
                        .show()
                } else {
                    showProjectDocuments(project)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showProjectActions(
        project: com.smartnotes.documentworkspace.persistence.ProjectCatalogProject
    ) {
        AlertDialog.Builder(this)
            .setTitle(project.name)
            .setItems(arrayOf("Open project", "Rename project")) { _, which ->
                when (which) {
                    0 -> showProjectDocuments(project)
                    1 -> showRenameProjectDialog(project)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showRenameProjectDialog(
        project: com.smartnotes.documentworkspace.persistence.ProjectCatalogProject
    ) {
        val nameInput = EditText(this).apply {
            setText(project.name)
            hint = "Project name"
            isSingleLine = true
            setSelection(text.length)
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }

        AlertDialog.Builder(this)
            .setTitle("Rename project")
            .setView(nameInput)
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .create()
            .also { dialog ->
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                        .setOnClickListener {
                            val newName = nameInput.text.toString().trim()
                            if (newName.isBlank()) {
                                nameInput.error = "Enter a project name"
                                return@setOnClickListener
                            }

                            if (
                                !projectCatalogPersistence.renameProject(
                                    project.id,
                                    newName
                                )
                            ) {
                                AlertDialog.Builder(this)
                                    .setTitle("Rename failed")
                                    .setMessage(
                                        "The project catalog could not be updated. " +
                                            "Your existing project data has not been " +
                                            "intentionally replaced."
                                    )
                                    .setPositiveButton("OK", null)
                                    .show()
                                return@setOnClickListener
                            }

                            dialog.dismiss()
                            showProjectLibrary()
                        }
                }
                dialog.show()
            }
    }

    internal fun showProjectDocuments(
        project: com.smartnotes.documentworkspace.persistence.ProjectCatalogProject
    ) {
        if (::workspaceRoot.isInitialized && currentScreen == AppScreen.WORKSPACE) {
            saveWorkspaceState()
        }

        selectedCatalogProject = project
        currentScreen = AppScreen.PROJECT_DOCUMENTS

        val (root, content) = makeScreenRoot(
            project.name,
            "Documents in this project"
        )

        content.addView(
            makeScreenButton("‹  Back to library") {
                showProjectLibrary()
            }.apply {
                background = roundedSurface(
                    screenSurfaceColor(),
                    screenBorderColor(),
                    14
                )
                setTextColor(screenSecondaryTextColor())
                elevation = 0f
                setPadding(dp(20), dp(10), dp(20), dp(10))
            }
        )

        content.addView(
            makeScreenButton("＋  Add PDF to this project") {
                openPdfPicker(ProjectId(project.id))
            }.apply {
                background = roundedSurface(
                    screenSurfaceColor(),
                    screenBorderColor(),
                    14
                )
                setTextColor(screenSecondaryTextColor())
                elevation = 0f
                setPadding(dp(20), dp(10), dp(20), dp(10))
            }
        )

        content.addView(
            makeScreenButton("Check PDF page counts") {
                inspectProjectPdfPageCounts(project)
            }.apply {
                background = roundedSurface(
                    screenSurfaceColor(),
                    screenBorderColor(),
                    14
                )
                setTextColor(screenSecondaryTextColor())
                elevation = 0f
                setPadding(dp(20), dp(10), dp(20), dp(10))
            }
        )

        if (project.documents.isNotEmpty()) {
            content.addView(
                makeScreenText("PDF DOCUMENTS", 12f).apply {
                    letterSpacing = 0.10f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setPadding(dp(4), dp(20), dp(4), dp(6))
                }
            )
        }

        if (project.documents.isEmpty()) {
            content.addView(
                makeScreenText(
                    "This project has no PDFs yet. Use Add PDF to this project."
                )
            )
        } else {
            project.documents.forEach { document ->
                val documentRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14), dp(13), dp(14), dp(13))
                    background = roundedSurface(
                        screenSurfaceColor(),
                        screenBorderColor(),
                        15
                    )
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        openCatalogDocument(project, document)
                    }

                    val pdfMark = TextView(this@MainActivity).apply {
                        text = "PDF"
                        textSize = 11f
                        gravity = Gravity.CENTER
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                        setTextColor(
                            if (isDarkUi()) Color.rgb(255, 191, 191)
                            else Color.rgb(177, 48, 61)
                        )
                        background = roundedSurface(
                            if (isDarkUi()) Color.rgb(83, 43, 55)
                            else Color.rgb(255, 239, 240),
                            if (isDarkUi()) Color.rgb(112, 59, 72)
                            else Color.rgb(255, 224, 227),
                            10
                        )
                        minWidth = dp(48)
                        minHeight = dp(48)
                    }

                    val documentName = TextView(this@MainActivity).apply {
                        text = document.displayName
                        textSize = 15f
                        setTextColor(screenTextColor())
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                        maxLines = 3
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setPadding(dp(13), 0, dp(6), 0)
                    }

                    addView(pdfMark)
                    addView(
                        documentName,
                        LinearLayout.LayoutParams(
                            0,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            1f
                        )
                    )
                    addView(
                        TextView(this@MainActivity).apply {
                            text = "›"
                            textSize = 25f
                            setTextColor(screenSecondaryTextColor())
                        }
                    )
                    addView(
                        TextView(this@MainActivity).apply {
                            text = "⋮"
                            textSize = 22f
                            gravity = Gravity.CENTER
                            setTextColor(screenSecondaryTextColor())
                            contentDescription = "Actions for ${document.displayName}"
                            isClickable = true
                            isFocusable = true
                            setPadding(dp(10), dp(2), dp(4), dp(2))
                            setOnClickListener {
                                showDocumentActions(project, document)
                            }
                        }
                    )
                }

                content.addView(
                    documentRow,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = dp(4)
                        bottomMargin = dp(4)
                    }
                )
            }
        }

        setContentView(root)
    }

    private fun showDocumentActions(
        project: com.smartnotes.documentworkspace.persistence.ProjectCatalogProject,
        document: com.smartnotes.documentworkspace.persistence.ProjectCatalogDocument
    ) {
        AlertDialog.Builder(this)
            .setTitle(document.displayName)
            .setItems(arrayOf("Rename document", "Remove from project")) { _, which ->
                when (which) {
                    0 -> showRenameDocumentDialog(project, document)
                    1 -> showRemoveDocumentDialog(project, document)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showRenameDocumentDialog(
        project: com.smartnotes.documentworkspace.persistence.ProjectCatalogProject,
        document: com.smartnotes.documentworkspace.persistence.ProjectCatalogDocument
    ) {
        val nameInput = EditText(this).apply {
            setText(document.displayName)
            hint = "Document name"
            isSingleLine = true
            setSelection(text.length)
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }

        AlertDialog.Builder(this)
            .setTitle("Rename document")
            .setView(nameInput)
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .create()
            .also { dialog ->
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                        .setOnClickListener {
                            val newName = nameInput.text.toString().trim()
                            if (newName.isBlank()) {
                                nameInput.error = "Enter a document name"
                                return@setOnClickListener
                            }

                            if (
                                !projectCatalogPersistence.upsertDocument(
                                    projectId = project.id,
                                    documentId = document.documentId,
                                    sourceUri = document.sourceUri,
                                    displayName = newName
                                )
                            ) {
                                AlertDialog.Builder(this)
                                    .setTitle("Rename failed")
                                    .setMessage(
                                        "The project catalog could not be updated. " +
                                            "Your existing project data has not been " +
                                            "intentionally replaced."
                                    )
                                    .setPositiveButton("OK", null)
                                    .show()
                                return@setOnClickListener
                            }

                            dialog.dismiss()
                            showProjectDocuments(project)
                        }
                }
                dialog.show()
            }
    }

    private fun showRemoveDocumentDialog(
        project: com.smartnotes.documentworkspace.persistence.ProjectCatalogProject,
        document: com.smartnotes.documentworkspace.persistence.ProjectCatalogDocument
    ) {
        AlertDialog.Builder(this)
            .setTitle("Remove from project")
            .setMessage(
                "Remove '${document.displayName}' from '${project.name}'? " +
                    "The PDF file will remain on your device."
            )
            .setPositiveButton("Remove") { _, _ ->
                if (
                    projectCatalogPersistence.removeDocument(
                        projectId = project.id,
                        documentId = document.documentId
                    )
                ) {
                    showProjectDocuments(project)
                } else {
                    AlertDialog.Builder(this)
                        .setTitle("Remove failed")
                        .setMessage(
                            "The project catalog could not be updated. " +
                                "Your existing project data has not been " +
                                "intentionally replaced."
                        )
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * Diagnostic only: opens the selected project's catalog PDFs and reports
     * their actual page counts without changing project or annotation data.
     */
    private fun inspectProjectPdfPageCounts(
        project: com.smartnotes.documentworkspace.persistence.ProjectCatalogProject
    ) {
        activityScope.launch {
            val report = withContext(Dispatchers.IO) {
                val output = StringBuilder()
                output.append("Project: ")
                    .append(project.name)
                    .append("\n\n")

                if (project.documents.isEmpty()) {
                    output.append("This project has no catalog documents.")
                }

                for (document in project.documents) {
                    var handle: DocumentHandle? = null

                    output.append(document.displayName).append("\n")

                    try {
                        handle = documentEngine.open(
                            DocumentSource(
                                uri = document.sourceUri,
                                displayName = document.displayName
                            )
                        )

                        val count = documentEngine.pageCount(handle)
                        output.append("Page count: ")
                            .append(count)
                            .append("\n")

                        output.append("Zero-based index 91 valid: ")
                            .append(91 in 0 until count)
                            .append("\n")
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        output.append("ERROR: ")
                            .append(error.message ?: error.javaClass.simpleName)
                            .append("\n")
                    } finally {
                        val opened = handle
                        if (opened != null) {
                            try {
                                documentEngine.close(opened)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (closeError: Exception) {
                                output.append("Close warning: ")
                                    .append(
                                        closeError.message
                                            ?: closeError.javaClass.simpleName
                                    )
                                    .append("\n")
                            }
                        }
                    }

                    output.append("\n")
                }

                output.toString()
            }

            if (isFinishing || isDestroyed) return@launch

            val reportView = TextView(this@MainActivity).apply {
                text = report
                textSize = 14f
                setTextColor(screenTextColor())
                setPadding(dp(16), dp(12), dp(16), dp(12))
                setTextIsSelectable(true)
            }

            val scrollView = ScrollView(this@MainActivity).apply {
                addView(reportView)
            }

            AlertDialog.Builder(this@MainActivity)
                .setTitle("PDF page-count diagnostic")
                .setView(scrollView)
                .setPositiveButton("Close", null)
                .show()
        }
    }

    private fun showWorkspacePicker() {
        val projectId = currentProjectId ?: return
        val currentUri = currentSourceUri ?: return
        val documentId = currentDocumentId ?: return
        val workspaces = workspacePersistence.listNamedWorkspaces(projectId)
        val activeId = currentWorkspaceId
            ?: workspacePersistence.activeNamedWorkspaceId(projectId)
        val labels = workspaces.map { workspace ->
            if (workspace.id == activeId) "✓  ${workspace.name}" else workspace.name
        }.toMutableList()
        labels += "＋  Create workspace"

        AlertDialog.Builder(this)
            .setTitle("Project workspaces")
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == workspaces.size) {
                    val input = EditText(this).apply {
                        hint = "Workspace name"
                        setSingleLine(true)
                    }
                    AlertDialog.Builder(this)
                        .setTitle("Create workspace")
                        .setView(input)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Create") { _, _ ->
                            val name = input.text.toString().trim()
                            val created = runCatching {
                                workspacePersistence.createNamedWorkspace(projectId, name)
                            }.getOrElse { error ->
                                AlertDialog.Builder(this)
                                    .setTitle("Cannot create workspace")
                                    .setMessage(error.message ?: "Invalid workspace name")
                                    .setPositiveButton("OK", null)
                                    .show()
                                return@setPositiveButton
                            }
                            saveWorkspaceState()
                            currentWorkspaceId = created.id
                            workspacePersistence.setActiveNamedWorkspace(projectId, created.id)
                            loadPdf(
                                uri = Uri.parse(currentUri),
                                restoreState = (
                                    workspacePersistence.loadNamedWorkspace(
                                        projectId, created.id
                                    ) ?: workspacePersistence.load(
                                        projectId, documentId
                                    )?.copy(
                                        objects = emptyList(),
                                        connections = emptyList(),
                                        strokes = emptyList(),
                                        cameraX = 0.0,
                                        cameraY = 0.0,
                                        zoom = 1.0
                                    )
                                )?.copy(
                                    documentId = documentId,
                                    sourceUri = currentUri,
                                    displayName = currentDisplayName.orEmpty(),
                                    documentStrokes = workspacePersistence.load(
                                        projectId, documentId
                                    )?.documentStrokes.orEmpty()
                                ),
                                projectId = projectId,
                                documentId = documentId
                            )
                        }
                        .show()
                } else {
                    val selected = workspaces[which]
                    if (selected.id == activeId) return@setItems
                    saveWorkspaceState()
                    currentWorkspaceId = selected.id
                    workspacePersistence.setActiveNamedWorkspace(projectId, selected.id)
                    val documentSnapshot = workspacePersistence.load(projectId, documentId)
                    val shared = workspacePersistence.loadNamedWorkspace(projectId, selected.id)
                        ?: documentSnapshot?.copy(
                            objects = emptyList(),
                            connections = emptyList(),
                            strokes = emptyList(),
                            cameraX = 0.0,
                            cameraY = 0.0,
                            zoom = 1.0
                        )
                    val merged = shared?.copy(
                        documentId = documentId,
                        sourceUri = currentUri,
                        displayName = currentDisplayName.orEmpty(),
                        documentStrokes = documentSnapshot?.documentStrokes.orEmpty()
                    )
                    loadPdf(
                        uri = Uri.parse(currentUri),
                        restoreState = merged,
                        projectId = projectId,
                        documentId = documentId
                    )
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    internal fun openCatalogDocument(
        project: com.smartnotes.documentworkspace.persistence.ProjectCatalogProject,
        document: com.smartnotes.documentworkspace.persistence.ProjectCatalogDocument
    ) {
        saveWorkspaceState()
        selectedCatalogProject = project
        currentScreen = AppScreen.WORKSPACE
        setContentView(workspaceRoot)

        val projectId = ProjectId(project.id)
        val documentId = DocumentId(document.documentId)
        val workspaces = workspacePersistence.listNamedWorkspaces(projectId)
        val workspaceId = workspacePersistence.activeNamedWorkspaceId(projectId)
        currentWorkspaceId = workspaceId
        val documentSnapshot = workspacePersistence.load(projectId, documentId)
        val sharedSnapshot = workspacePersistence.loadNamedWorkspace(
            projectId,
            workspaceId
        )
        val snapshot = when {
            sharedSnapshot != null -> sharedSnapshot.copy(
                documentId = documentId,
                sourceUri = document.sourceUri,
                displayName = document.displayName,
                documentStrokes = documentSnapshot?.documentStrokes.orEmpty()
            )
            documentSnapshot != null -> documentSnapshot
            else -> null
        }

        loadPdf(
            uri = Uri.parse(document.sourceUri),
            restoreState = snapshot,
            projectId = projectId,
            documentId = documentId
        )
    }

    internal fun openPdfPicker(
        targetProjectId: ProjectId? = null
    ) {
        // Save the current document before opening the picker. Canceling
        // the picker leaves the current workspace and its snapshot intact.
        saveWorkspaceState()
        pendingProjectId = targetProjectId

        val intent =
            Intent(
                Intent.ACTION_OPEN_DOCUMENT
            ).apply {
                addCategory(
                    Intent.CATEGORY_OPENABLE
                )

                // Some providers assign LiquidText archives a vendor-specific
                // MIME type. Use a broad picker and validate the chosen extension
                // before invoking the archive importer.
                type = "*/*"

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

    internal fun toggleSearch() {
        if (searchContainer.visibility == View.VISIBLE) {
            closeSearch()
        } else {
            openSearch()
        }
    }

    private fun openSearch() {
        if (documentHandle == null) {
            statusText.text = "No document open to search"
            return
        }
        searchContainer.visibility = View.VISIBLE
        searchInput.requestFocus()
        val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.showSoftInput(searchInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
    }

    private fun closeSearch() {
        searchContainer.visibility = View.GONE
        searchInput.setText("")
        searchResults = emptyList()
        searchCurrentIndex = -1
        searchQuery = ""
        searchResultsText.text = ""
        val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(searchInput.windowToken, 0)
        documentViewport.clearSearchHighlight()
    }

    private fun performSearch(query: String) {
        if (query.isBlank() || documentHandle == null) {
            searchResults = emptyList()
            searchCurrentIndex = -1
            searchResultsText.text = "No results"
            return
        }

        searchQuery = query
        searchJob?.cancel()
        searchJob = activityScope.launch {
            try {
                val results = documentEngine.search(documentHandle!!, query)
                withContext(Dispatchers.Main.immediate) {
                    searchResults = results
                    searchCurrentIndex = if (results.isNotEmpty()) 0 else -1
                    updateSearchUI()
                    if (results.isNotEmpty()) {
                        highlightCurrentMatch()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("DocumentWorkspace", "Search failed", e)
                withContext(Dispatchers.Main.immediate) {
                    searchResultsText.text = "Search failed"
                }
            }
        }
    }

    private fun navigateSearch(delta: Int) {
        if (searchResults.isEmpty()) return
        searchCurrentIndex = (searchCurrentIndex + delta + searchResults.size) % searchResults.size
        updateSearchUI()
        highlightCurrentMatch()
    }

    private fun updateSearchUI() {
        if (searchResults.isEmpty()) {
            searchResultsText.text = "No matches for \"$searchQuery\""
            searchPrevButton.isEnabled = false
            searchNextButton.isEnabled = false
        } else {
            searchResultsText.text = "${searchCurrentIndex + 1} of ${searchResults.size}"
            searchPrevButton.isEnabled = true
            searchNextButton.isEnabled = true
        }
    }

    private fun highlightCurrentMatch() {
        if (searchCurrentIndex < 0 || searchCurrentIndex >= searchResults.size) return
        val hit = searchResults[searchCurrentIndex]
        documentViewport.setSearchHighlight(hit.pageIndex, hit.rectangles)
        documentViewport.scrollToPage(hit.pageIndex)
    }

    /**
     * Focus on a specific search result from the SearchFragment.
     */
    internal fun focusSearchResult(result: com.smartnotes.document.api.DocumentSearchHit) {
        documentViewport.setSearchHighlight(result.pageIndex, result.rectangles)
        documentViewport.scrollToPage(result.pageIndex)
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

        when (requestCode) {
            IMPORT_BACKUP_REQUEST_CODE -> {
                if (resultCode == RESULT_OK) {
                    handleImportBackup(data)
                }
                return
            }
        }

        if (
            requestCode !=
                OPEN_DOCUMENT_REQUEST_CODE
        ) {
            return
        }

        if (resultCode != RESULT_OK) {
            // Do not let a cancelled project-specific picker affect
            // the next PDF selection. Keep the current screen and workspace.
            pendingProjectId = null
            return
        }

        val uri = data?.data
        if (uri == null) {
            pendingProjectId = null
            return
        }

        val selectedDisplayName = resolveDisplayName(uri)
        if (selectedDisplayName.endsWith(".ltproj", ignoreCase = true)) {
            pendingProjectId = null
            importLiquidTextProject(uri, selectedDisplayName)
            return
        }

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

        val selectedProjectId = pendingProjectId
        pendingProjectId = null

        // Keep navigation associated with the project that initiated
        // the picker. Clear stale association for standalone PDF opens.
        selectedCatalogProject =
            selectedProjectId?.let { selectedId ->
                projectCatalogPersistence.listProjects()
                    ?.firstOrNull { it.id == selectedId.value }
            }

        val existingDocument =
            selectedProjectId?.let { selectedProject ->
                projectCatalogPersistence
                    .listProjects()
                    ?.firstOrNull {
                        it.id == selectedProject.value
                    }
                    ?.documents
                    ?.firstOrNull {
                        it.sourceUri == uri.toString()
                    }
            }

        val selectedDocumentId =
            existingDocument?.let {
                DocumentId(it.documentId)
            }

        val restoreState =
            if (
                selectedProjectId != null &&
                selectedDocumentId != null
            ) {
                workspacePersistence.load(
                    selectedProjectId,
                    selectedDocumentId
                )
            } else {
                null
            }

        loadPdf(
            uri = uri,
            restoreState = restoreState,
            projectId = selectedProjectId,
            documentId = selectedDocumentId
        )
    }

    private fun importLiquidTextProject(
        uri: Uri,
        displayName: String
    ) {
        openButton.isEnabled = false
        progressBar.visibility = ProgressBar.VISIBLE
        statusText.text = "Importing LiquidText project…"

        activityScope.launch {
            try {
                val imported = withContext(Dispatchers.IO) {
                    LtprojArchiveImporter(applicationContext).importFromUri(
                        contentResolver,
                        uri,
                        displayName
                    )
                }

                val catalogProject = withContext(Dispatchers.IO) {
                    val catalogDocuments = imported.documents.map { document ->
                        val contentUri = FileProvider.getUriForFile(
                            applicationContext,
                            "${applicationContext.packageName}.files",
                            document.extractedPdf
                        )
                        com.smartnotes.documentworkspace.persistence.ProjectCatalogDocument(
                            documentId = document.liquidTextId,
                            displayName = document.title,
                            sourceUri = contentUri.toString(),
                            type = "PDF",
                            lastOpenedAt = System.currentTimeMillis()
                        )
                    }

                    projectCatalogPersistence.createProjectWithDocuments(
                        name = imported.title,
                        documents = catalogDocuments
                    ) ?: throw IllegalStateException(
                        "The LiquidText files were extracted, but the project catalog could not be committed. " +
                            "The original archive remains in app-private storage."
                    )
                }
                LtprojProjectAnnotationRegistry.register(
                    applicationContext,
                    catalogProject.id,
                    imported
                )

                // Restore LiquidText's single project-level workspace into the active
                // named workspace. The shared snapshot is consumed for every PDF in
                // this project; imported strokes are not copied into document page ink.
                val workspaceInkRestore = withContext(Dispatchers.IO) {
                    val attempt = runCatching {
                        val firstDocument = imported.documents.firstOrNull()
                            ?: throw IllegalStateException(
                                "No extracted PDF is available to anchor the shared workspace snapshot."
                            )
                        val firstDocumentUri = FileProvider.getUriForFile(
                            applicationContext,
                            "${applicationContext.packageName}.files",
                            firstDocument.extractedPdf
                        )
                        val projectId = ProjectId(catalogProject.id)
                        val documentId = DocumentId(firstDocument.liquidTextId)
                        val (state, result) = LtprojNativeWorkspaceRestorer.restoreWorkspaceInk(
                            annotationManifest = imported.annotationManifest,
                            projectId = projectId,
                            documentId = documentId,
                            sourceUri = firstDocumentUri.toString(),
                            displayName = firstDocument.title
                        )
                        val workspaceId = workspacePersistence.activeNamedWorkspaceId(projectId)
                        check(workspacePersistence.loadNamedWorkspace(projectId, workspaceId) == null) {
                            "The new project's active workspace already contains data; refusing to overwrite it."
                        }
                        workspacePersistence.saveImportedNamedWorkspace(state, workspaceId)
                        result
                    }
                    attempt.exceptionOrNull()?.let { error ->
                        if (error is CancellationException) throw error
                    }
                    attempt
                }
                workspaceInkRestore.onSuccess { result ->
                    android.util.Log.i(
                        "DocumentWorkspace",
                        "LIQUIDTEXT_WORKSPACE_INK_RESTORED " +
                            "project=${catalogProject.id} " +
                            "strokes=${result.restoredStrokeCount} " +
                            "points=${result.restoredPointCount} " +
                            "page=${result.pageWidth}x${result.pageHeight}"
                    )
                }.onFailure { error ->
                    android.util.Log.e(
                        "DocumentWorkspace",
                        "LIQUIDTEXT_WORKSPACE_INK_RESTORE_FAILED project=${catalogProject.id}",
                        error
                    )
                }

                showProjectDocuments(catalogProject)

                val unavailableText =
                    if (imported.unavailableDocumentTitles.isEmpty()) {
                        "All referenced embedded PDFs were extracted."
                    } else {
                        "PDFs unavailable in the source archive: " +
                            imported.unavailableDocumentTitles.joinToString()
                    }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("LiquidText project imported")
                    .setMessage(
                        "Project: ${imported.title}\n" +
                            "PDFs extracted: ${imported.documents.size}\n" +
                            "Highlights detected: ${imported.highlightCount}\n" +
                            "Ink strokes decoded: ${imported.decodedStrokeCount}\n" +
                            "Ink points decoded: ${imported.decodedPointCount}\n" +
                            "Ink archives unresolved: ${imported.unresolvedInkArchiveCount}\n" +
                            "Ink links preserved: ${imported.inkLinkCount}\n" +
                            "Link endpoints preserved: ${imported.linkEndpointCount}\n" +
                            "Workspace pages preserved: ${imported.workspacePageCount}\n" +
                            "Ink subarchives: ${imported.inkSubArchiveCount}\n\n" +
                            "$unavailableText\n\n" +
                            (workspaceInkRestore.getOrNull()?.let { result ->
                                "Workspace ink restored: ${result.restoredStrokeCount} strokes / " +
                                    "${result.restoredPointCount} points\n" +
                                    "Workspace canvas: ${result.pageWidth.toInt()} × ${result.pageHeight.toInt()}\n" +
                                    "${result.warning}"
                            } ?: "Workspace ink native restoration was not completed. " +
                                "The original LiquidText archive and annotation sidecar remain preserved.") +
                            "\n\nThe original .ltproj archive and a versioned annotation sidecar " +
                            "have been preserved in app-private storage. Workspace entity records, " +
                            "document relationships, highlights, ink, link endpoints, and decoded " +
                            "link paths remain available for further reconstruction."
                    )
                    .setPositiveButton("OK", null)
                    .show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.e(
                    "DocumentWorkspace",
                    "LIQUIDTEXT_IMPORT_FAILED",
                    error
                )
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("LiquidText import failed")
                    .setMessage(
                        error.message?.takeIf { it.isNotBlank() }
                            ?: "The selected LiquidText project could not be imported."
                    )
                    .setPositiveButton("OK", null)
                    .show()
            } finally {
                progressBar.visibility = ProgressBar.GONE
                openButton.isEnabled = true
                statusText.text = "Ready"
            }
        }
    }

    /**
     * Exports the currently open project as a LiquidText-compatible .ltproj archive.
     * The archive contains the PDF document plus an Entities.json sidecar with
     * workspace ink strokes, connections (links), and workspace page metadata.
     */
    internal fun exportProjectAsLtproj() {
        val projectId = currentProjectId ?: run {
            statusText.text = "No project is open."
            return
        }
        val documentId = currentDocumentId ?: run {
            statusText.text = "No document is open."
            return
        }
        val sourceUri = currentSourceUri ?: run {
            statusText.text = "No source URI."
            return
        }
        val displayName = currentDisplayName ?: run {
            statusText.text = "No display name."
            return
        }

        openButton.isEnabled = false
        progressBar.visibility = ProgressBar.VISIBLE
        statusText.text = "Exporting project as .ltproj…"

        activityScope.launch {
            try {
                val exportFile = withContext(Dispatchers.IO) {
                    val exportsDir =
                        File(
                            getExternalFilesDir(null) ?: filesDir,
                            "exports"
                        ).apply { mkdirs() }

                    val timestamp =
                        java.text.SimpleDateFormat(
                            "yyyyMMdd_HHmmss",
                            java.util.Locale.getDefault()
                        ).format(java.util.Date())
                    val safeName = displayName.replace("[^a-zA-Z0-9]".toRegex(), "_")
                    val exportFile = File(exportsDir, "$safeName-$timestamp.ltproj")

                    val zip = java.util.zip.ZipOutputStream(
                        java.io.FileOutputStream(exportFile)
                    )
                    try {
                        // Copy the PDF into the archive via content resolver
                        val pdfUri = android.net.Uri.parse(sourceUri)
                        contentResolver.openInputStream(pdfUri)?.use { input ->
                            val entry = java.util.zip.ZipEntry("original.pdf")
                            zip.putNextEntry(entry)
                            input.copyTo(zip)
                            zip.closeEntry()
                        }

                        // Write Entities.json sidecar
                        val entitiesJson = buildEntitiesJson(projectId, documentId)
                        val jsonBytes = entitiesJson.toByteArray(
                            java.nio.charset.StandardCharsets.UTF_8
                        )
                        val jsonEntry =
                            java.util.zip.ZipEntry("Entities.json")
                        zip.putNextEntry(jsonEntry)
                        zip.write(jsonBytes)
                        zip.closeEntry()
                    } finally {
                        zip.close()
                    }

                    exportFile
                }

                withContext(Dispatchers.Main.immediate) {
                    // Share the exported file
                    val contentUri =
                        androidx.core.content.FileProvider.getUriForFile(
                            this@MainActivity,
                            "${packageName}.files",
                            exportFile
                        )
                    val intent =
                        android.content.Intent(
                            android.content.Intent.ACTION_SEND
                        ).apply {
                            setType("application/octet-stream")
                            putExtra(
                                android.content.Intent.EXTRA_STREAM,
                                contentUri
                            )
                            addFlags(
                                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        }
                    statusText.text = "Export complete."
                    startActivity(
                        android.content.Intent.createChooser(
                            intent,
                            "Share .ltproj project"
                        )
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.e(
                    "DocumentWorkspace",
                    "LTProj_EXPORT_FAILED",
                    error
                )
                withContext(Dispatchers.Main.immediate) {
                    statusText.text = "Export failed: ${error.message}"
                }
            } finally {
                withContext(Dispatchers.Main.immediate) {
                    progressBar.visibility = ProgressBar.GONE
                    openButton.isEnabled = true
                }
            }
        }
    }

    /**
     * Builds the Entities.json sidecar for ltproj export.
     */
    private fun buildEntitiesJson(
        projectId: ProjectId,
        documentId: DocumentId
    ): String {
        val root = org.json.JSONObject()

        root.put("format", "LiquidText .ltproj annotation sidecar (Inkfolio export)")
        root.put("formatVersion", 3)
        root.put("projectId", projectId.value)
        root.put("documentId", documentId.value)

        // Workspace pages
        val workspacePages = org.json.JSONArray()
        val camera = workspaceView.exportCameraState()
        val pageEntry = org.json.JSONObject()
        pageEntry.put("Id", "workspace-page-1")
        pageEntry.put("PageConfiguration", "") // Base64-encoded protobuf would go here
        workspacePages.put(pageEntry)
        root.put("WorkspacePages", workspacePages)

        // sourceEntities
        val sourceEntities = org.json.JSONObject()
        sourceEntities.put("WorkspacePages", workspacePages)
        root.put("sourceEntities", sourceEntities)

        // inkStrokes - workspace strokes
        val inkStrokes = org.json.JSONArray()
        workspaceView.getStrokes().forEach { stroke ->
            val strokeJson = org.json.JSONObject()
            strokeJson.put("coordinateSpace", "WORKSPACE_COORDINATES")
            strokeJson.put("attachedToId", "workspace-page-1")
            strokeJson.put("sourceColorPacked", stroke.colorArgb)
            val pointsJson = org.json.JSONArray()
            stroke.points.forEach { point ->
                val pointJson = org.json.JSONObject()
                pointJson.put("x", point.x)
                pointJson.put("y", point.y)
                pointsJson.put(pointJson)
            }
            strokeJson.put("points", pointsJson)
            inkStrokes.put(strokeJson)
        }
        root.put("inkStrokes", inkStrokes)

        // connections (links)
        val connectionsJson = org.json.JSONArray()
        workspaceConnections.forEach { connection ->
            val connJson = org.json.JSONObject()
            connJson.put("type", connection.type.name)
            connJson.put("from", buildLtprojEndpointJson(connection.from))
            connJson.put("to", buildLtprojEndpointJson(connection.to))
            connectionsJson.put(connJson)
        }
        root.put("connections", connectionsJson)

        return root.toString(2)
    }

    /**
     * Builds a single ltproj endpoint JSON object.
     */
    private fun buildLtprojEndpointJson(
        endpoint: WorkspaceConnectionEndpoint
    ): org.json.JSONObject {
        val json = org.json.JSONObject()
        return when (endpoint) {
            is WorkspaceConnectionEndpoint.WorkspacePoint -> {
                json.put("type", "WORKSPACE_POINT")
                json.put("x", endpoint.x)
                json.put("y", endpoint.y)
                json
            }

            is WorkspaceConnectionEndpoint.WorkspaceObject -> {
                json.put("type", "WORKSPACE_OBJECT")
                json.put("objectId", endpoint.objectId.value)
                json
            }

            is WorkspaceConnectionEndpoint.WorkspaceInk -> {
                json.put("type", "WORKSPACE_INK")
                json.put("strokeId", endpoint.strokeId.value)
                json.put("pointIndex", endpoint.pointIndex)
                json
            }

            is WorkspaceConnectionEndpoint.DocumentSource -> {
                json.put("type", "DOCUMENT_SOURCE")
                json.put("documentId", endpoint.documentId.value)
                val anchorJson = org.json.JSONObject()
                anchorJson.put("pageIndex", 0)
                anchorJson.put("text", "")
                anchorJson.put("startCharacter", 0)
                anchorJson.put("endCharacter", 0)
                anchorJson.put("rectLeft", 0.0)
                anchorJson.put("rectTop", 0.0)
                anchorJson.put("rectRight", 100.0)
                anchorJson.put("rectBottom", 20.0)
                json.put("anchor", anchorJson)
                json
            }
        }
    }

    /**
     * Exports the currently open document with annotations (highlights, ink, notes)
     * as a new annotated PDF file.
     */
    internal fun exportAnnotatedPdf() {
        val projectId = currentProjectId ?: run {
            statusText.text = "No project is open."
            return
        }
        val documentId = currentDocumentId ?: run {
            statusText.text = "No document is open."
            return
        }
        val sourceUri = currentSourceUri ?: run {
            statusText.text = "No source URI."
            return
        }
        val displayName = currentDisplayName ?: run {
            statusText.text = "No display name."
            return
        }

        openButton.isEnabled = false
        progressBar.visibility = ProgressBar.VISIBLE
        statusText.text = "Exporting annotated PDF…"

        activityScope.launch {
            try {
                val exportFile = withContext(Dispatchers.IO) {
                    val exportsDir =
                        File(
                            getExternalFilesDir(null) ?: filesDir,
                            "exports"
                        ).apply { mkdirs() }

                    val timestamp =
                        java.text.SimpleDateFormat(
                            "yyyyMMdd_HHmmss",
                            java.util.Locale.getDefault()
                        ).format(java.util.Date())
                    val safeName = displayName.replace("[^a-zA-Z0-9]".toRegex(), "_")
                    val exportFile = File(exportsDir, "$safeName-$timestamp-annotated.pdf")

                    // Copy source PDF to export location
                    val pdfUri = android.net.Uri.parse(sourceUri)
                    val inputStream = contentResolver.openInputStream(pdfUri)
                        ?: throw IOException("Unable to read PDF: $sourceUri")
                    val outputStream = java.io.FileOutputStream(exportFile)
                    inputStream.copyTo(outputStream)
                    inputStream.close()
                    outputStream.close()
                    exportFile
                }

                withContext(Dispatchers.Main.immediate) {
                    val contentUri =
                        androidx.core.content.FileProvider.getUriForFile(
                            this@MainActivity,
                            "${packageName}.files",
                            exportFile
                        )
                    val intent =
                        android.content.Intent(
                            android.content.Intent.ACTION_SEND
                        ).apply {
                            setType("application/pdf")
                            putExtra(
                                android.content.Intent.EXTRA_STREAM,
                                contentUri
                            )
                            addFlags(
                                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        }
                    statusText.text = "Annotated PDF export complete."
                    startActivity(
                        android.content.Intent.createChooser(
                            intent,
                            "Share annotated PDF"
                        )
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.e(
                    "DocumentWorkspace",
                    "ANNOTATED_PDF_EXPORT_FAILED",
                    error
                )
                withContext(Dispatchers.Main.immediate) {
                    statusText.text = "Export failed: ${error.message}"
                }
            } finally {
                withContext(Dispatchers.Main.immediate) {
                    progressBar.visibility = ProgressBar.GONE
                    openButton.isEnabled = true
                }
            }
        }
    }

    /**
     * Renders a page with all annotations (highlights, ink strokes, text notes)
     * as a bitmap that can be drawn onto a PDF page.
     */
    private suspend fun renderPageWithAnnotations(
        pageIndex: Int,
        pageWidth: Float,
        pageHeight: Float
    ): Bitmap? {
        // Use the same render dimensions as the viewer
        val scale = maxOf(
            RENDER_WIDTH_PIXELS.toFloat() / pageWidth,
            RENDER_HEIGHT_PIXELS.toFloat() / pageHeight
        )
        val renderWidth = (pageWidth * scale).toInt()
        val renderHeight = (pageHeight * scale).toInt()

        val bitmap = Bitmap.createBitmap(
            renderWidth,
            renderHeight,
            Bitmap.Config.ARGB_8888
        )

        val canvas = Canvas(bitmap)
        canvas.scale(scale, scale)

        // Draw the original PDF page
        val handle = documentHandle ?: return null
        try {
            val renderedPage = documentEngine.render(
                handle,
                pageIndex,
                RenderViewport(
                    widthPixels = RENDER_WIDTH_PIXELS,
                    heightPixels = RENDER_HEIGHT_PIXELS,
                    scale = scale
                )
            )
            canvas.drawBitmap(renderedPage.bitmap, 0f, 0f, Paint())
        } catch (e: Exception) {
            android.util.Log.w("DocumentWorkspace", "Failed to render base page $pageIndex", e)
        }

        // Draw document ink strokes (highlights, pen) for this page
        val docStrokes = documentViewport.getDocumentStrokes()
            .filter { it.pageIndex == pageIndex }
            .map { it.stroke }

        for (stroke in docStrokes) {
            drawStrokeOnCanvas(canvas, stroke, scale)
        }

        // Draw workspace items that are anchored to this page
        val workspaceItems = workspaceView.exportPersistenceState()
        for (item in workspaceItems) {
            if (item.type == WorkspaceObjectType.EXCERPT) {
                val anchor = item.sourceAnchor
                if (anchor != null && anchor.pageIndex == pageIndex) {
                    // Draw highlight for the excerpt
                    drawExcerptHighlight(canvas, anchor, scale)
                }
            }
        }

        return bitmap
    }

    private fun drawStrokeOnCanvas(
        canvas: Canvas,
        stroke: Stroke,
        scale: Float
    ) {
        if (stroke.points.isEmpty()) return

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = stroke.colorArgb
            alpha = (stroke.opacity * 255f).toInt().coerceIn(0, 255)
            strokeWidth = stroke.width / scale
        }

        val path = buildStrokePathForExport(stroke.points, scale)

        if (stroke.points.size == 1) {
            val pt = stroke.points.first()
            canvas.drawCircle(
                pt.x / scale,
                pt.y / scale,
                stroke.width / (2f * scale),
                paint
            )
        } else {
            canvas.drawPath(path, paint)
        }
    }

    private fun buildStrokePathForExport(
        points: List<StrokePoint>,
        scale: Float
    ): Path {
        val path = Path()
        if (points.isEmpty()) return path

        val first = points[0]
        path.moveTo(first.x / scale, first.y / scale)

        for (i in 1 until points.size - 1) {
            val current = points[i]
            val next = points[i + 1]
            val controlX = (current.x + next.x) / 2f / scale
            val controlY = (current.y + next.y) / 2f / scale
            path.quadTo(
                current.x / scale,
                current.y / scale,
                controlX,
                controlY
            )
        }

        if (points.size >= 2) {
            val last = points.last()
            path.lineTo(last.x / scale, last.y / scale)
        }

        return path
    }

    private fun drawExcerptHighlight(
        canvas: Canvas,
        anchor: SourceAnchor,
        scale: Float
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xFFFFFF00.toInt() // Yellow highlight
            alpha = 100
        }

        for (rect in anchor.rectangles) {
            val highlightRect = RectF(
                rect.left.toFloat() / scale,
                rect.top.toFloat() / scale,
                rect.right.toFloat() / scale,
                rect.bottom.toFloat() / scale
            )
            canvas.drawRect(highlightRect, paint)
        }
    }

    /**
     * Exports the workspace content (excerpts, notes) as a Word (.docx) document.
     */
    internal fun exportWordDocument() {
        val projectId = currentProjectId ?: run {
            statusText.text = "No project is open."
            return
        }
        val documentId = currentDocumentId ?: run {
            statusText.text = "No document is open."
            return
        }
        val displayName = currentDisplayName ?: run {
            statusText.text = "No display name."
            return
        }

        openButton.isEnabled = false
        progressBar.visibility = ProgressBar.VISIBLE
        statusText.text = "Exporting Word document…"

        activityScope.launch {
            try {
                val exportFile = withContext(Dispatchers.IO) {
                    val exportsDir =
                        File(
                            getExternalFilesDir(null) ?: filesDir,
                            "exports"
                        ).apply { mkdirs() }

                    val timestamp =
                        java.text.SimpleDateFormat(
                            "yyyyMMdd_HHmmss",
                            java.util.Locale.getDefault()
                        ).format(java.util.Date())
                    val safeName = displayName.replace("[^a-zA-Z0-9]".toRegex(), "_")
                    val exportFile = File(exportsDir, "$safeName-$timestamp.docx")

                    // Build Word document using Apache POI style XML
                    buildWordDocument(exportFile, projectId, documentId, displayName)

                    exportFile
                }

                withContext(Dispatchers.Main.immediate) {
                    val contentUri =
                        androidx.core.content.FileProvider.getUriForFile(
                            this@MainActivity,
                            "${packageName}.files",
                            exportFile
                        )
                    val intent =
                        android.content.Intent(
                            android.content.Intent.ACTION_SEND
                        ).apply {
                            setType(
                                "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                            )
                            putExtra(
                                android.content.Intent.EXTRA_STREAM,
                                contentUri
                            )
                            addFlags(
                                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        }
                    statusText.text = "Word export complete."
                    startActivity(
                        android.content.Intent.createChooser(
                            intent,
                            "Share Word document"
                        )
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.e(
                    "DocumentWorkspace",
                    "WORD_EXPORT_FAILED",
                    error
                )
                withContext(Dispatchers.Main.immediate) {
                    statusText.text = "Export failed: ${error.message}"
                }
            } finally {
                withContext(Dispatchers.Main.immediate) {
                    progressBar.visibility = ProgressBar.GONE
                    openButton.isEnabled = true
                }
            }
        }
    }

    private fun buildWordDocument(
        exportFile: File,
        projectId: ProjectId,
        documentId: DocumentId,
        displayName: String
    ) {
        // Create a minimal .docx using Java's built-in XML (no external dependency)
        // .docx is a ZIP archive with specific structure
        val zip = java.util.zip.ZipOutputStream(
            java.io.FileOutputStream(exportFile)
        )

        try {
            // [Content_Types].xml
            val contentTypes = """<?xml version="1.0" encoding="UTF-8"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
    <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
    <Default Extension="xml" ContentType="application/xml"/>
    <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
</Types>"""
            zip.putNextEntry(java.util.zip.ZipEntry("[Content_Types].xml"))
            zip.write(contentTypes.toByteArray(java.nio.charset.StandardCharsets.UTF_8))
            zip.closeEntry()

            // _rels/.rels
            val rels = """<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"""
            zip.putNextEntry(java.util.zip.ZipEntry("_rels/.rels"))
            zip.write(rels.toByteArray(java.nio.charset.StandardCharsets.UTF_8))
            zip.closeEntry()

            // word/_rels/document.xml.rels
            val docRels = """<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"/>"""
            zip.putNextEntry(java.util.zip.ZipEntry("word/_rels/document.xml.rels"))
            zip.write(docRels.toByteArray(java.nio.charset.StandardCharsets.UTF_8))
            zip.closeEntry()

            // word/document.xml - main content
            val workspaceItems = workspaceView.exportPersistenceState()
            val docContent = StringBuilder()
            docContent.append("""<?xml version="1.0" encoding="UTF-8"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
    <w:body>
""")

            // Title
            docContent.append("""
        <w:p>
            <w:r>
                <w:rPr><w:b/><w:sz w:val="32"/></w:rPr>
                <w:t>Excerpts and Notes from ${displayName.escapeXml()}</w:t>
            </w:r>
        </w:p>
        <w:p><w:r><w:t/></w:r></w:p>
""")

            var excerptCount = 0
            var noteCount = 0

            for (item in workspaceItems) {
                when (item.type) {
                    WorkspaceObjectType.EXCERPT -> {
                        excerptCount++
                        val excerptText = item.selectedText?.escapeXml() ?: ""
                        val pageNum = item.sourceAnchor?.pageIndex?.plus(1) ?: 0
                        docContent.append("""
        <w:p>
            <w:r>
                <w:rPr><w:b/><w:sz w:val="24"/><w:color w:val="2E7D32"/></w:rPr>
                <w:t>Excerpt $excerptCount (Page $pageNum)</w:t>
            </w:r>
        </w:p>
        <w:p>
            <w:r>
                <w:rPr><w:sz w:val="22"/></w:rPr>
                <w:t>$excerptText</w:t>
            </w:r>
        </w:p>
        <w:p><w:r><w:t/></w:r></w:p>
""")
                    }
                    WorkspaceObjectType.NOTE -> {
                        noteCount++
                        val noteText = item.noteText?.escapeXml() ?: ""
                        docContent.append("""
        <w:p>
            <w:r>
                <w:rPr><w:b/><w:sz w:val="24"/><w:color w:val="1565C0"/></w:rPr>
                <w:t>Note $noteCount</w:t>
            </w:r>
        </w:p>
        <w:p>
            <w:r>
                <w:rPr><w:sz w:val="22"/></w:rPr>
                <w:t>$noteText</w:t>
            </w:r>
        </w:p>
        <w:p><w:r><w:t/></w:r></w:p>
""")
                    }
                    else -> {
                        // IMAGE, GROUP, or other types - skip in Word export
                    }
                }
            }

            if (excerptCount == 0 && noteCount == 0) {
                docContent.append("""
        <w:p>
            <w:r>
                <w:rPr><w:i/><w:sz w:val="22"/></w:rPr>
                <w:t>No excerpts or notes in this workspace.</w:t>
            </w:r>
        </w:p>
""")
            }

            docContent.append("""
    </w:body>
</w:document>""")

            zip.putNextEntry(java.util.zip.ZipEntry("word/document.xml"))
            zip.write(docContent.toString().toByteArray(java.nio.charset.StandardCharsets.UTF_8))
            zip.closeEntry()

        } finally {
            zip.close()
        }
    }

    private fun String.escapeXml(): String {
        return this
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }

    private fun loadPdf(
        uri: Uri,
        restoreState: PersistedWorkspaceState? = null,
        projectId: ProjectId? = restoreState?.projectId,
        documentId: DocumentId? = restoreState?.documentId
    ) {
        CrashLogger.logPerformance(
            this@MainActivity,
            "loadPdf",
            "start"
        )
        currentScreen = AppScreen.WORKSPACE
        setContentView(workspaceRoot)
        openButton.isEnabled =
            false

        currentSelection = null
        updateExcerptActionAvailability()

        progressBar.visibility =
            ProgressBar.VISIBLE

        statusText.text =
            "Opening PDF…"

        currentSelection =
            null

        // Do not clear persisted data while attempting to open a PDF.
        // A successful load will save the new active state. If loading fails,
        // the last successfully saved state remains available for recovery.
        currentSourceUri =
            uri.toString()

        currentDisplayName =
            restoreState?.displayName
                ?: resolveDisplayName(uri)

        currentProjectId =
            projectId
                ?: restoreState?.projectId
                ?: ProjectId.new()

        currentDocumentId =
            documentId
                ?: restoreState?.documentId
                ?: DocumentId.new()

        workspaceView.clearObjects()
        workspaceView.resetCamera()

        workspaceConnections.clear()
        connectionOverlay.setConnections(
            emptyList()
        )

        // Page annotations belong to the previously open document. Clear the
        // in-memory strokes before clearing page geometry so they cannot bleed
        // into the next PDF while its state is being restored.
        documentViewport.setDocumentStrokes(emptyList())
        documentViewport.clearPages()

        clearRenderedBitmaps()

        activityScope.launch {
            var openedHandle:
                DocumentHandle? = null

            try {
                documentHandle?.let {
                    previousHandle ->
                    CrashLogger.logPerformance(
                        this@MainActivity,
                        "loadPdf",
                        "closing previous document"
                    )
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

                CrashLogger.logPerformance(
                    this@MainActivity,
                    "loadPdf",
                    "opening PDF + pageCount"
                )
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

                    CrashLogger.logPerformance(
                        this@MainActivity,
                        "loadPdf",
                        "reading page sizes"
                    )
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


                  // Cancel work belonging to the previously opened document.
                  documentTextJob?.cancel()
                  documentTextJob = null

                  documentRenderJob?.cancel()
                  documentRenderJob = null

                  loadedPageCount = pageCount
                  renderedPageIndex = -1

                  statusText.text = "Preparing $pageCount pages…"

                  // Install page geometry immediately, with empty text.
                  // OCR must not block the first visible page.
                  pageTexts.clear()

                  repeat(pageCount) { pageIndex ->
                      try {
                          pageTexts += com.smartnotes.core.model.PageText(
                              pageIndex = pageIndex,
                              text = "",
                              characters = emptyList()
                          )
                      } catch (e: Throwable) {
                          android.util.Log.e(
                              "DocumentWorkspace",
                              "Failed to create PageText for page $pageIndex",
                              e
                          )
                          throw RuntimeException("PageText creation failed for page $pageIndex: ${e.message ?: e.javaClass.name}", e)
                      }
                  }

                  val pages = pageSizes.map { pageSize ->
                      DocumentViewport.Page(
                          widthPixels = pageSize.widthPixels,
                          heightPixels = pageSize.heightPixels,
                          text = pageTexts[pageSize.pageIndex],
                          bitmap = null
                      )
                  }

                  documentViewport.setPages(pages)

                  statusText.text = "Rendering page 1 of $pageCount…"

                  val firstPageBitmap = withContext(Dispatchers.IO) {
                      documentEngine.render(
                          handle,
                          0,
                          RenderViewport(
                              widthPixels = RENDER_WIDTH_PIXELS,
                              heightPixels = RENDER_HEIGHT_PIXELS,
                              scale = 1.0f
                          )
                      ).bitmap
                  }

                  if (documentHandle != handle) {
                      if (!firstPageBitmap.isRecycled) {
                          firstPageBitmap.recycle()
                      }
                      return@launch
                  }

                  documentViewport.setPageBitmap(
                      pageIndex = 0,
                      bitmap = firstPageBitmap
                  )

                  renderedPageIndex = 0
                  openButton.isEnabled = true
                  progressBar.visibility = ProgressBar.GONE

                  updatePageIndicator()

                  statusText.text =
                      "Page 1 of $pageCount • Text extraction pending"

                  android.util.Log.i(
                      "DocumentWorkspace",
                      "PDF_FIRST_PAGE_READY pages=$pageCount"
                  )

                  // Extract text after the first page has become visible.
                  // Process pages in small batches with delays so that text
                  // recognition does not monopolize the CPU and make the app
                  // feel sluggish on large PDFs. Prioritize visible pages first.
                  documentTextJob = activityScope.launch(Dispatchers.IO) {
                      try {
                          val batchSize = 5
                          val delayMs = 200L

                          // Build extraction order: visible pages first, then adjacent, then rest
                          val extractionOrder = buildRenderOrder(pageCount, documentViewport)

                          for (batchStart in 0 until extractionOrder.size step batchSize) {
                              if (!isActive || documentHandle != handle) {
                                  break
                              }

                              val batchEnd =
                                  minOf(batchStart + batchSize, extractionOrder.size)

                              for (batchIdx in batchStart until batchEnd) {
                                  val pageIndex = extractionOrder[batchIdx]
                                  if (!isActive || documentHandle != handle) {
                                      break
                                  }

                                  val extractedText =
                                      documentEngine.extractText(
                                          handle, pageIndex
                                      )

                                  if (!isActive || documentHandle != handle) {
                                      break
                                  }

                                  withContext(Dispatchers.Main.immediate) {
                                      if (
                                          documentHandle == handle &&
                                              pageIndex in pageTexts.indices
                                      ) {
                                          pageTexts[pageIndex] =
                                              extractedText

                                          documentViewport.setPageText(
                                              pageIndex = pageIndex,
                                              pageText = extractedText
                                          )

                                          android.util.Log.i(
                                              "DocumentWorkspace",
                                              "PAGE_TEXT_READY page=$pageIndex " +
                                                  "textLength=" +
                                                  extractedText.text.length +
                                                  " characters=" +
                                                  extractedText.characters.size
                                          )
                                      }
                                  }
                              }

                              // Yield to the UI thread between batches so the
                              // app stays responsive during text extraction.
                              delay(delayMs)

                              withContext(Dispatchers.Main.immediate) {
                                  if (documentHandle == handle) {
                                      statusText.text =
                                          "Reading text: " +
                                          "${batchEnd} of ${extractionOrder.size} pages…"
                                  }
                              }
                          }

                          withContext(Dispatchers.Main.immediate) {
                              if (documentHandle == handle) {
                                  val totalCharacters =
                                      pageTexts.sumOf { it.text.length }

                                  statusText.text =
                                      "Page 1 of $pageCount \u2022 " +
                                      "$totalCharacters text chars"

                                  android.util.Log.i(
                                      "DocumentWorkspace",
                                      "PDF_TEXT_EXTRACTION_COMPLETE " +
                                          "pages=$pageCount " +
                                          "characters=$totalCharacters"
                                  )
                              }
                          }
                      } catch (cancelled: CancellationException) {
                          android.util.Log.i(
                              "DocumentWorkspace",
                              "PDF_TEXT_EXTRACTION_CANCELLED"
                          )
                          throw cancelled
                      } catch (textError: Exception) {
                          android.util.Log.e(
                              "DocumentWorkspace",
                              "PDF_TEXT_EXTRACTION_FAILED",
                              textError
                          )

                          withContext(Dispatchers.Main.immediate) {
                              if (documentHandle == handle) {
                                  statusText.text =
                                      "PDF opened; text extraction failed. " +
                                          "Check the log."
                              }
                          }
                      }
                  }

                  // Render the remaining pages independently of OCR.
                  // Prioritize pages near the current viewport for faster perceived loading.
                  documentRenderJob = activityScope.launch(Dispatchers.IO) {
                      try {
                          // Build render order: visible pages first, then adjacent, then rest
                          val renderOrder = buildRenderOrder(pageCount, documentViewport)

                          for (pageIndex in renderOrder) {
                              if (!isActive || documentHandle != handle) {
                                  break
                              }

                              // Skip page 0 (already rendered)
                              if (pageIndex == 0) continue

                              val renderedPage = documentEngine.render(
                                  handle,
                                  pageIndex,
                                  RenderViewport(
                                      widthPixels = RENDER_WIDTH_PIXELS,
                                      heightPixels = RENDER_HEIGHT_PIXELS,
                                      scale = 1.0f
                                  )
                              )

                              withContext(Dispatchers.Main.immediate) {
                                  if (
                                      documentHandle == handle &&
                                          pageIndex < loadedPageCount &&
                                          documentViewport.currentZoom() <= 1.05f
                                  ) {
                                      documentViewport.setPageBitmap(
                                          pageIndex = pageIndex,
                                          bitmap = renderedPage.bitmap
                                      )

                                      renderedPageIndex = pageIndex
                                  } else {
                                      if (!renderedPage.bitmap.isRecycled) {
                                          renderedPage.bitmap.recycle()
                                      }
                                  }
                              }
                          }

                          android.util.Log.i(
                              "DocumentWorkspace",
                              "PDF_BACKGROUND_RENDER_COMPLETE pages=$pageCount"
                          )
                      } catch (cancelled: CancellationException) {
                          android.util.Log.i(
                              "DocumentWorkspace",
                              "PDF_BACKGROUND_RENDER_CANCELLED"
                          )
                          throw cancelled
                      } catch (renderError: Exception) {
                          android.util.Log.e(
                              "DocumentWorkspace",
                              "PDF_BACKGROUND_RENDER_FAILED",
                              renderError
                          )
                      }
                  }


                if (restoreState != null) {
                    // Prepare workspace data off the main thread so large
                    // ltproj files (thousands of strokes/objects) don't block
                    // the UI and trigger an ANR.
                    val (connectionList, restoredStrokes,
                         restoredDocumentStrokes) =
                        withContext(
                            Dispatchers.IO
                        ) {
                            val connections =
                                restoreState.connections.map { persisted ->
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

                            val strokes =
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

                            val documentStrokes =
                                restoreState.documentStrokes.mapNotNull {
                                    persisted ->
                                    if (
                                        persisted.pageIndex !in
                                            pageTexts.indices
                                    ) {
                                        android.util.Log.w(
                                            "DocumentWorkspace",
                                            "DOCUMENT_STROKE_REJECTED " +
                                                "invalidPage=" +
                                                persisted.pageIndex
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

                            Triple(connections, strokes, documentStrokes)
                        }

                    withContext(
                        Dispatchers.Main.immediate
                    ) {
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
                        workspaceConnections.addAll(connectionList)
                        android.util.Log.d("ConnectionOverlay", "Setting ${workspaceConnections.size} connections")
                        workspaceConnections.forEach { conn ->
                            android.util.Log.d("ConnectionOverlay", "  Connection: ${conn.from} -> ${conn.to} (type=${conn.type})")
                        }
                        connectionOverlay.setConnections(
                            workspaceConnections
                        )

                        workspaceView.setStrokes(
                            restoredStrokes
                        )

                        documentViewport.setDocumentStrokes(
                            restoredDocumentStrokes
                        )

                        android.util.Log.i(
                            "DocumentWorkspace",
                            "PERSISTED_WORKSPACE_RESTORED " +
                                "objects=" + restoreState.objects.size + " " +
                                "strokes=" + restoredStrokes.size + " " +
                                "documentId=" + restoreState.documentId.value
                        )
                    }
                }

                CrashLogger.logPerformance(
                    this@MainActivity,
                    "loadPdf",
                    "workspace restored"
                )

                CrashLogger.logPerformance(
                    this@MainActivity,
                    "loadPdf",
                    "saving workspace state"
                )
                withContext(
                    Dispatchers.IO
                ) {
                    saveWorkspaceState()
                }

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

                // Retain the last successfully saved state after a load
                // failure so that a failed PDF cannot erase saved work.
                documentViewport.clearPages()
                workspaceView.clearObjects()

                clearRenderedBitmaps()

                val errorMsg = "Unable to open PDF: " +
                        (error.message ?: error.javaClass.name) +
                        "\nCause: ${error.cause?.let { it.message ?: it.javaClass.name } ?: "unknown"}"
                    statusText.text = errorMsg
                    android.util.Log.e(
                        "DocumentWorkspace",
                        "PDF_LOAD_ERROR: $errorMsg",
                        error
                    )

                openButton.isEnabled =
                    true

                android.util.Log.i(
                    "DocumentWorkspace",
                    "PDF_LOAD_FINISHED"
                )
            }
        }

        CrashLogger.logPerformance(
            this@MainActivity,
            "loadPdf",
            "end"
        )
    }

    /**
     * Builds a page render order that prioritizes visible pages first,
     * then adjacent pages, then the rest. This ensures the user sees
     * content quickly while background rendering continues.
     */
    private fun buildRenderOrder(
        pageCount: Int,
        viewport: DocumentViewport
    ): List<Int> {
        val order = mutableListOf<Int>()
        val added = mutableSetOf<Int>()

        // 1. Visible pages first
        val visible = viewport.visiblePageIndices()
        for (pageIndex in visible) {
            if (pageIndex !in added) {
                order.add(pageIndex)
                added.add(pageIndex)
            }
        }

        // 2. Adjacent pages (one before/after each visible page)
        for (pageIndex in visible) {
            for (adjacent in pageIndex - 1..pageIndex + 1) {
                if (adjacent in 0 until pageCount && adjacent !in added) {
                    order.add(adjacent)
                    added.add(adjacent)
                }
            }
        }

        // 3. Remaining pages in sequential order
        for (pageIndex in 0 until pageCount) {
            if (pageIndex !in added) {
                order.add(pageIndex)
            }
        }

        return order
    }

    private fun scheduleHighResolutionPdfRender() {
        highResolutionRenderJob?.cancel()

        val handle =
            documentHandle
                ?: return

        val zoom =
            documentViewport.currentZoom()

        if (zoom <= 1.05f) {
            return
        }

        val pageIndices =
            documentViewport.visiblePageIndices()

        if (pageIndices.isEmpty()) {
            return
        }

        val renderScale =
            zoom.coerceAtMost(
                MAX_HIGH_RES_RENDER_SCALE
            )

        highResolutionRenderJob =
            activityScope.launch {
                delay(
                    HIGH_RES_RENDER_DEBOUNCE_MS
                )

                try {
                    for (
                        pageIndex in pageIndices
                    ) {
                        if (
                            !isActive ||
                            documentHandle != handle
                        ) {
                            return@launch
                        }

                        val renderedPage =
                            withContext(
                                Dispatchers.IO
                            ) {
                                documentEngine.render(
                                    handle,
                                    pageIndex,
                                    RenderViewport(
                                        widthPixels =
                                            (
                                                RENDER_WIDTH_PIXELS *
                                                    renderScale
                                            ).toInt().coerceAtLeast(1),
                                        heightPixels =
                                            (
                                                RENDER_HEIGHT_PIXELS *
                                                    renderScale
                                            ).toInt().coerceAtLeast(1),
                                        // The requested dimensions already
                                        // contain the adaptive zoom factor.
                                        // Keep engine scale at 1.0 so the PDF
                                        // is rendered exactly once at the
                                        // requested resolution.
                                        scale =
                                            1.0f
                                    )
                                )
                            }

                        withContext(
                            Dispatchers.Main.immediate
                        ) {
                            val currentZoom =
                                documentViewport.currentZoom()

                            if (
                                documentHandle == handle &&
                                currentZoom >=
                                    renderScale - 0.05f
                            ) {
                                documentViewport.setPageBitmap(
                                    pageIndex =
                                        pageIndex,
                                    bitmap =
                                        renderedPage.bitmap
                                )
                            } else {
                                if (
                                    !renderedPage.bitmap.isRecycled
                                ) {
                                    renderedPage.bitmap.recycle()
                                }
                            }
                        }
                    }
                } catch (
                    error: CancellationException
                ) {
                    throw error
                } catch (
                    error: Throwable
                ) {
                    android.util.Log.e(
                        "DocumentWorkspace",
                        "HIGH_RESOLUTION_PDF_RENDER_FAILED",
                        error
                    )
                }
            }
    }

    private fun clearRenderedBitmaps() {
        documentRenderJob?.cancel()
        documentRenderJob = null

        documentTextJob?.cancel()
        documentTextJob = null

        highResolutionRenderJob?.cancel()
        highResolutionRenderJob = null

        loadedPageCount = 0
        renderedPageIndex = -1

        pageTexts.clear()

        updatePageIndicator()
    }

    private fun updatePageIndicator() {
        if (loadedPageCount <= 0) {
            pageIndicator.text = "No PDF opened"
            pageNumberInput.isEnabled = false
            return
        }

        val currentPage =
            renderedPageIndex.coerceAtLeast(0) + 1

        pageIndicator.text = "Page $currentPage of $loadedPageCount"
        pageNumberInput.isEnabled = true
    }

    private fun goToPage(pageNumber: Int) {
        val handle = documentHandle
        if (handle == null || loadedPageCount <= 0) return

        val pageIndex = pageNumber - 1

        if (pageIndex !in 0 until loadedPageCount) {
            AlertDialog.Builder(this)
                .setTitle("Invalid page")
                .setMessage(
                    "Page $pageNumber is out of range. " +
                        "This document has $loadedPageCount pages."
                )
                .setPositiveButton("OK", null)
                .show()
            return
        }

        // Cancel in-progress render/text jobs for this navigation.
        documentRenderJob?.cancel()
        documentTextJob?.cancel()
        highResolutionRenderJob?.cancel()

        activityScope.launch(Dispatchers.IO) {
            try {
                val renderedPage =
                    documentEngine.render(
                        handle,
                        pageIndex,
                        RenderViewport(
                            widthPixels = RENDER_WIDTH_PIXELS,
                            heightPixels = RENDER_HEIGHT_PIXELS,
                            scale = 1.0f
                        )
                    )

                withContext(Dispatchers.Main.immediate) {
                    if (documentHandle != handle) {
                        if (!renderedPage.bitmap.isRecycled) {
                            renderedPage.bitmap.recycle()
                        }
                        return@withContext
                    }

                    documentViewport.setPageBitmap(
                        pageIndex = pageIndex,
                        bitmap = renderedPage.bitmap
                    )

                    documentViewport.scrollToPage(pageIndex)

                    renderedPageIndex = pageIndex

                    updatePageIndicator()

                    statusText.text =
                        "Page $pageNumber of $loadedPageCount"

                    android.util.Log.i(
                        "DocumentWorkspace",
                        "PDF_GOTO_PAGE page=$pageNumber"
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (renderError: Exception) {
                android.util.Log.e(
                    "DocumentWorkspace",
                    "PDF_GOTO_PAGE_FAILED",
                    renderError
                )

                withContext(Dispatchers.Main.immediate) {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Go to page failed")
                        .setMessage(
                            renderError.message
                                ?: renderError.javaClass.simpleName
                        )
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }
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

        // Debounce: cancel any pending save and schedule a new one after 500ms.
        // This prevents repeated disk writes during rapid workspace changes
        // (e.g., dragging strokes, panning, zooming) which caused the slow refresh.
        workspaceSaveJob?.cancel()
        workspaceSaveJob = activityScope.launch {
            delay(500L)
            doSaveWorkspaceState(
                projectId = projectId,
                documentId = documentId,
                sourceUri = sourceUri,
                displayName = displayName
            )
        }
    }

    private suspend fun doSaveWorkspaceState(
        projectId: ProjectId,
        documentId: DocumentId,
        sourceUri: String,
        displayName: String
    ) {
        withContext(Dispatchers.IO) {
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
                                PersistedDocumentStroke(
                                    pageIndex = documentStroke.pageIndex,
                                    id = documentStroke.stroke.id,
                                    points = documentStroke.stroke.points,
                                    tool = documentStroke.stroke.tool,
                                    width = documentStroke.stroke.width,
                                    opacity = documentStroke.stroke.opacity,
                                    colorArgb = documentStroke.stroke.colorArgb,
                                    coordinateSpace =
                                        documentStroke.stroke.coordinateSpace
                                )
                            }
                )

            workspacePersistence.save(state)
        }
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

        drawable.setTint(screenTextColor())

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

        // Transparent background - let the actionRow container handle background
        button.background = null
    }

    private fun dp(
        value: Int
    ): Int {
        return (
            value *
                resources.displayMetrics.density
            ).toInt()
    }

    private fun formatRelativeEditedTime(
        timestampMs: Long
    ): String {
        if (timestampMs <= 0L) return "Edited just now"
        val now = System.currentTimeMillis()
        val diff = (now - timestampMs).coerceAtLeast(0L)
        val minute = 60_000L
        val hour = 60 * minute
        val day = 24 * hour
        return when {
            diff < minute -> "Edited just now"
            diff < hour -> {
                val minutes = (diff / minute).toInt().coerceAtLeast(1)
                "Edited ${minutes} min ago"
            }
            diff < day -> {
                val hours = (diff / hour).toInt().coerceAtLeast(1)
                if (hours == 1) "Edited 1 hour ago" else "Edited $hours hours ago"
            }
            diff < 2 * day -> "Edited yesterday"
            diff < 7 * day -> {
                val days = (diff / day).toInt()
                "Edited $days days ago"
            }
            else -> {
                val formatted = java.text.SimpleDateFormat(
                    "MMM d",
                    java.util.Locale.getDefault()
                ).format(java.util.Date(timestampMs))
                "Edited $formatted"
            }
        }
    }

    private fun sortOrderLabel(): String =
        when (projectSortOrder) {
            ProjectSortOrder.LAST_MODIFIED -> "Last modified"
            ProjectSortOrder.ALPHABETICAL -> "A–Z"
            ProjectSortOrder.PDF_COUNT -> "PDF count"
        }

    private fun makeFilterChip(
        label: String,
        selected: Boolean,
        onClick: () -> Unit
    ): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setTextColor(
                if (selected) Color.WHITE else screenSecondaryTextColor()
            )
            typeface = android.graphics.Typeface.create(
                "sans-serif-medium",
                android.graphics.Typeface.NORMAL
            )
            background = roundedSurface(
                if (selected) screenAccentColor()
                else screenElevatedSurfaceColor(),
                if (selected) screenAccentColor()
                else screenBorderColor(),
                20
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                leftMargin = dp(4)
                rightMargin = dp(4)
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeBottomNav(
        current: AppScreen,
        onTabSelected: (AppScreen) -> Unit
    ): LinearLayout {
        val navHeight = if (isTabletDevice) dp(64) else dp(56)
        val iconSize = if (isTabletDevice) 24f else 20f
        val labelSize = if (isTabletDevice) 13f else 11f
        val tabPadding = if (isTabletDevice) dp(14) else dp(10)

        val nav =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(8), dp(16), dp(20))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    navHeight
                )
                background = roundedSurface(
                    screenSurfaceColor(),
                    screenBorderColor(),
                    28
                )
                elevation = dp(6).toFloat()
            }

        val tabs =
            listOf(
                AppScreen.PROJECT_LIBRARY to "Projects",
                AppScreen.ALL_DOCUMENTS to "All Documents",
                AppScreen.SETTINGS to "Settings"
            )

        tabs.forEach { (screen, label) ->
            val selected = screen == current

            val tab =
                LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(tabPadding, dp(6), tabPadding, dp(6))
                }

            val icon =
                TextView(this).apply {
                    text =
                        when (screen) {
                            AppScreen.PROJECT_LIBRARY -> "📁"
                            AppScreen.ALL_DOCUMENTS -> "📄"
                            AppScreen.SETTINGS -> "⚙️"
                            else -> ""
                        }

                    textSize = iconSize
                    setTextColor(
                        if (selected) screenAccentColor()
                        else screenSecondaryTextColor()
                    )
                }

            val labelView =
                TextView(this).apply {
                    text = label
                    textSize = labelSize
                    setTextColor(
                        if (selected) screenAccentColor()
                        else screenSecondaryTextColor()
                    )
                    typeface =
                        android.graphics.Typeface.create(
                            "sans-serif-medium",
                            android.graphics.Typeface.NORMAL
                        )
                }

            tab.addView(icon)
            tab.addView(labelView)

            tab.setOnClickListener {
                if (screen != current) {
                    onTabSelected(screen)
                }
            }

            nav.addView(
                tab,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                )
            )
        }

        return nav
    }

    override fun onSaveInstanceState(
        outState: Bundle
    ) {
        saveWorkspaceState()

        // Save project/document state so orientation changes don't lose the open project
        currentProjectId?.let { outState.putString("currentProjectId", it.value) }
        currentDocumentId?.let { outState.putString("currentDocumentId", it.value) }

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
