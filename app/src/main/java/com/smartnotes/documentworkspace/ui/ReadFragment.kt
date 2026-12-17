package com.smartnotes.documentworkspace.ui

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.card.MaterialCardView
import com.smartnotes.documentworkspace.MainActivity
import com.smartnotes.documentworkspace.R
import com.smartnotes.documentworkspace.databinding.FragmentReadBinding
import com.smartnotes.documentworkspace.reader.DocumentViewport
import com.smartnotes.documentworkspace.reader.DocumentViewport.Page
import com.smartnotes.documentworkspace.reader.DocumentViewport.Listener
import com.smartnotes.document.selection.SelectionResult
import com.smartnotes.document.api.DocumentSearchHit
import com.smartnotes.core.model.InkTool
import com.smartnotes.core.model.SourceAnchor
import com.smartnotes.documentworkspace.workspace.ConnectionOverlayView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class ReadFragment : Fragment() {

    private var _binding: FragmentReadBinding? = null
    private val binding get() = _binding!!
    private var activity: MainActivity? = null
    private var searchJob: kotlinx.coroutines.Job? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentReadBinding.inflate(inflater, container, false)
        setHasOptionsMenu(true)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        activity = requireActivity() as MainActivity
        setupDocumentViewport()
        setupSearchOverlay()
        setupToolSwitcher()
        setupCompareModeIndicator()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        searchJob?.cancel()
        _binding = null
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        inflater.inflate(R.menu.read_fragment_menu, menu)
        super.onCreateOptionsMenu(menu, inflater)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_open_pdf -> activity?.openPdfPicker()
            R.id.action_export_pdf -> activity?.exportAnnotatedPdf()
            R.id.action_export_word -> activity?.exportWordDocument()
            R.id.action_export_ltproj -> activity?.exportProjectAsLtproj()
            R.id.action_compare_mode -> toggleCompareMode()
            R.id.action_study_mode -> activity?.showStudyMode()
            R.id.action_filter -> activity?.showFilterDialog()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun setupDocumentViewport() {
        val viewport = binding.documentViewport
        viewport.setListener(object : Listener {
            override fun onSelectionChanged(selection: SelectionResult) {
                activity?.onSelectionChanged(selection)
            }

            override fun onSelectionCleared() {
                activity?.onSelectionCleared()
            }

            override fun onAnnotationsChanged() {
                activity?.onDocumentAnnotationsChanged()
            }

            override fun onViewportChanged() {
                // Update connection overlay if needed
                activity?.onViewportChanged()
            }
        })
    }

    private fun setupSearchOverlay() {
        val searchInput = binding.searchInput
        val searchPrevButton = binding.searchPrevButton
        val searchNextButton = binding.searchNextButton
        val searchCloseButton = binding.searchCloseButton
        val searchResultsText = binding.searchResultsText

        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                performSearch(searchInput.text.toString())
                true
            } else {
                false
            }
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (s.isNullOrBlank()) {
                    closeSearch()
                } else {
                    performSearch(s.toString())
                }
            }
        })

        searchPrevButton.setOnClickListener { navigateSearch(-1) }
        searchNextButton.setOnClickListener { navigateSearch(1) }
        searchCloseButton.setOnClickListener { closeSearch() }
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
            val context = com.google.android.material.button.MaterialButton(requireContext()).context
            val styledContext = androidx.appcompat.view.ContextThemeWrapper(
                context, 
                com.google.android.material.R.style.Widget_Material3_Button_OutlinedButton
            )
            val button = com.google.android.material.button.MaterialButton(styledContext, null, 0).apply {
                text = tool.label
                setIconResource(tool.iconRes)
                iconGravity = com.google.android.material.button.MaterialButton.ICON_GRAVITY_START
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(dp(4), 0, dp(4), 0) }
                setOnClickListener {
                    if (tool.inkTool == null) {
                        binding.documentViewport.setInkTool(null)
                        activity?.workspaceView?.setInkTool(null)
                        activity?.updateAnnotationToolButtons()
                    } else {
                        binding.documentViewport.setInkTool(tool.inkTool)
                        activity?.workspaceView?.setInkTool(tool.inkTool)
                        activity?.updateAnnotationToolButtons()
                    }
                }
            }
            container.addView(button)
        }

        // Show/hide based on current tool
        updateToolSwitcherVisibility()
    }

    private fun updateToolSwitcherVisibility() {
        val tool = binding.documentViewport.getInkTool()
        binding.toolSwitcherOverlay.visibility = if (tool != null) View.VISIBLE else View.GONE
    }

    private fun setupCompareModeIndicator() {
        binding.compareModeIndicator.setOnClickListener {
            toggleCompareMode()
        }
    }

    private fun toggleCompareMode() {
        val enabled = binding.documentViewport.toggleCompareMode()
        binding.compareModeIndicator.visibility = if (enabled) View.VISIBLE else View.GONE
        binding.compareModeIndicator.text = if (enabled) getString(R.string.compare_mode_on) else getString(R.string.compare_mode_off)
        activity?.updateCompareModeButton(enabled)
    }

    fun getDocumentViewport(): DocumentViewport = binding.documentViewport

    fun showSearchOverlay() {
        binding.searchOverlay.visibility = View.VISIBLE
        binding.searchInput.requestFocus()
        val imm = requireContext().getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.showSoftInput(binding.searchInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
    }

    fun hideSearchOverlay() {
        binding.searchOverlay.visibility = View.GONE
        binding.searchInput.setText("")
        binding.documentViewport.clearSearchHighlight()
        val imm = requireContext().getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(binding.searchInput.windowToken, 0)
    }

    private fun performSearch(query: String) {
        if (query.isBlank() || activity?.documentHandle == null) {
            binding.searchResultsText.text = getString(R.string.search_no_results)
            binding.searchPrevButton.isEnabled = false
            binding.searchNextButton.isEnabled = false
            binding.searchMatchIndicator.visibility = View.GONE
            return
        }

        searchJob?.cancel()
        searchJob = lifecycleScope.launch {
            try {
                val results = activity?.documentEngine?.search(activity!!.documentHandle!!, query)
                if (results != null) {
                    requireActivity().runOnUiThread {
                        updateSearchUI(results)
                        if (results.isNotEmpty()) {
                            highlightCurrentMatch(results)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("ReadFragment", "Search failed", e)
                requireActivity().runOnUiThread {
                    binding.searchResultsText.text = getString(R.string.search_failed)
                }
            }
        }
    }

    private fun updateSearchUI(results: List<DocumentSearchHit>) {
        if (results.isEmpty()) {
            binding.searchResultsText.text = getString(R.string.search_no_matches, binding.searchInput.text.toString())
            binding.searchPrevButton.isEnabled = false
            binding.searchNextButton.isEnabled = false
            binding.searchMatchIndicator.visibility = View.GONE
        } else {
            binding.searchResultsText.text = getString(R.string.search_results_count, 1, results.size)
            binding.searchPrevButton.isEnabled = true
            binding.searchNextButton.isEnabled = true
            binding.searchMatchIndicator.setMatches(results.size)
            binding.searchMatchIndicator.visibility = View.VISIBLE
        }
    }

    private var searchCurrentIndex = 0

    private fun navigateSearch(delta: Int) {
        val results = activity?.searchResults ?: return
        if (results.isEmpty()) return
        searchCurrentIndex = (searchCurrentIndex + delta + results.size) % results.size
        updateSearchUI(results)
        highlightCurrentMatch(results)
    }

    private fun highlightCurrentMatch(results: List<DocumentSearchHit>) {
        if (searchCurrentIndex < 0 || searchCurrentIndex >= results.size) return
        val hit = results[searchCurrentIndex]
        binding.documentViewport.setSearchHighlight(hit.pageIndex, hit.rectangles)
        binding.documentViewport.scrollToPage(hit.pageIndex)
        binding.searchResultsText.text = getString(R.string.search_results_count, searchCurrentIndex + 1, results.size)
    }

    private fun closeSearch() {
        binding.searchOverlay.visibility = View.GONE
        binding.searchInput.setText("")
        binding.documentViewport.clearSearchHighlight()
        (activity as? com.smartnotes.documentworkspace.MainActivity)?.searchResults = emptyList()
        activity?.searchCurrentIndex = -1
        activity?.searchQuery = ""
    }

    private data class ToolButton(
        val label: String,
        val iconRes: Int,
        val inkTool: InkTool?
    )

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}