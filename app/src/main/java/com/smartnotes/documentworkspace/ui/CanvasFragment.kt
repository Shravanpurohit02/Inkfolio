package com.smartnotes.documentworkspace.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.card.MaterialCardView
import com.smartnotes.documentworkspace.MainActivity
import com.smartnotes.documentworkspace.R
import com.smartnotes.documentworkspace.databinding.FragmentCanvasBinding
import com.smartnotes.documentworkspace.workspace.ConnectionOverlayView
import com.smartnotes.documentworkspace.workspace.WorkspaceView
import com.smartnotes.core.model.InkTool
import com.smartnotes.core.model.ProjectId
import com.smartnotes.core.model.WorkspaceBounds
import com.smartnotes.core.model.WorkspaceObjectType
import kotlinx.coroutines.launch

class CanvasFragment : Fragment() {

    private var _binding: FragmentCanvasBinding? = null
    private val binding get() = _binding!!
    private var activity: MainActivity? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentCanvasBinding.inflate(inflater, container, false)
        setHasOptionsMenu(true)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        activity = requireActivity() as MainActivity
        setupWorkspaceView()
        setupConnectionOverlay()
        setupToolSwitcher()
        setupZoomControls()
        setupFilterIndicator()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        inflater.inflate(R.menu.canvas_fragment_menu, menu)
        super.onCreateOptionsMenu(menu, inflater)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_add_excerpt -> activity?.createExcerptFromSelection()
            R.id.action_add_note -> activity?.addNoteToWorkspace()
            R.id.action_import_pdf -> activity?.openPdfPicker()
            R.id.action_export_pdf -> activity?.exportAnnotatedPdf()
            R.id.action_export_word -> activity?.exportWordDocument()
            R.id.action_export_ltproj -> activity?.exportProjectAsLtproj()
            R.id.action_filter -> activity?.showFilterDialog()
            R.id.action_reset_zoom -> resetZoom()
            R.id.action_clear_workspace -> activity?.clearWorkspace()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun setupWorkspaceView() {
        val workspaceView = binding.workspaceView
        workspaceView.setListener(object : WorkspaceView.Listener {
            override fun onExcerptClicked(excerpt: com.smartnotes.core.model.Excerpt) {
                activity?.focusExcerptSource(excerpt)
            }

            override fun onWorkspaceChanged() {
                activity?.onWorkspaceChanged()
            }

            override fun onWorkspaceAnnotationsChanged() {
                activity?.onWorkspaceAnnotationsChanged()
            }

            override fun onWorkspaceVisualChanged() {
                activity?.onWorkspaceVisualChanged()
            }
        })
    }

    private fun setupConnectionOverlay() {
        // ConnectionOverlayView is configured via Listener in MainActivity
        // No additional setup needed here
    }

    private fun setupToolSwitcher() {
        val tools = listOf(
            ToolButton("Select", R.drawable.ic_select, null),
            ToolButton("Pen", R.drawable.ic_pen, InkTool.PEN),
            ToolButton("Highlighter", R.drawable.ic_highlight, InkTool.HIGHLIGHTER),
            ToolButton("Eraser", R.drawable.ic_eraser, InkTool.ERASER)
        )

        val container = binding.toolSwitcherButtons
        container.removeAllViews()

        tools.forEach { tool ->
            val button = com.google.android.material.button.MaterialButton(requireContext()).apply {
                text = tool.label
                setIconResource(tool.iconRes)
                isIconStart = true
                iconGravity = com.google.android.material.button.MaterialButton.ICON_GRAVITY_START
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(dp(4), 0, dp(4), 0) }
                style = com.google.android.material.R.style.Widget_Material3_Button_OutlinedButton
                setOnClickListener {
                    if (tool.inkTool == null) {
                        binding.workspaceView.setInkTool(null)
                        activity?.documentViewport?.setInkTool(null)
                        activity?.updateAnnotationToolButtons()
                    } else {
                        binding.workspaceView.setInkTool(tool.inkTool)
                        activity?.documentViewport?.setInkTool(tool.inkTool)
                        activity?.updateAnnotationToolButtons()
                    }
                }
            }
            container.addView(button)
        }

        updateToolSwitcherVisibility()
    }

    private fun updateToolSwitcherVisibility() {
        val tool = binding.workspaceView.getInkTool()
        binding.toolSwitcherOverlay.visibility = if (tool != null) View.VISIBLE else View.GONE
    }

    private fun setupZoomControls() {
        binding.zoomOutButton.setOnClickListener { zoomOut() }
        binding.zoomInButton.setOnClickListener { zoomIn() }
        binding.zoomResetButton.setOnClickListener { resetZoom() }
    }

    private fun zoomIn() {
        // Zoom in by scaling the view - we'll use a simple approach
        // by adjusting the camera position slightly and invalidating
        // This is a placeholder - a proper implementation would need WorkspaceView API
        binding.workspaceView.invalidate()
    }

    private fun zoomOut() {
        // Zoom out - placeholder
        binding.workspaceView.invalidate()
    }

    private fun resetZoom() {
        binding.workspaceView.resetCamera()
    }

    private fun setupFilterIndicator() {
        // Show filter indicator when filter is active
        // This would be updated by MainActivity when filter changes
    }

    fun getWorkspaceView(): WorkspaceView = binding.workspaceView

    fun showFilterIndicator(show: Boolean, tagCount: Int = 0, color: Int = 0) {
        binding.filterIndicator.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            val text = if (tagCount > 0) {
                getString(R.string.filter_active_tags, tagCount)
            } else {
                getString(R.string.filter_active)
            }
            binding.filterIndicatorText.text = text
        }
    }

    fun addExcerptToWorkspace(excerpt: com.smartnotes.core.model.Excerpt) {
        val projectId = activity?.currentProjectId ?: return
        binding.workspaceView.addExcerpt(projectId, excerpt)
    }

    fun addNoteToWorkspace(text: String) {
        val projectId = activity?.currentProjectId ?: return
        // Add note at center of visible area - use default bounds
        val bounds = WorkspaceBounds(
            x = 40.0,
            y = 40.0,
            width = 360.0,
            height = 220.0
        )
        binding.workspaceView.addNote(projectId, text, bounds)
    }

    private data class ToolButton(
        val label: String,
        val iconRes: Int,
        val inkTool: InkTool?
    )

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}