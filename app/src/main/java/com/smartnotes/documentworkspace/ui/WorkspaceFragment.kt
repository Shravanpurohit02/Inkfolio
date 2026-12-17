package com.smartnotes.documentworkspace.ui

import android.content.res.Configuration
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.ui.setupWithNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.smartnotes.documentworkspace.MainActivity
import com.smartnotes.documentworkspace.R
import com.smartnotes.documentworkspace.databinding.FragmentWorkspaceBinding
import com.smartnotes.documentworkspace.persistence.ProjectCatalogDocument
import com.smartnotes.documentworkspace.persistence.ProjectCatalogProject
import kotlinx.coroutines.launch

class WorkspaceFragment : Fragment() {

    private var _binding: FragmentWorkspaceBinding? = null
    private val binding get() = _binding!!
    private var navController: NavController? = null
    private var isLandscape = false
    private var isTablet = false
    private var sidebarAdapter: SidebarDocumentAdapter? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentWorkspaceBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupResponsiveLayout()
        setupToolbar()
        setupBottomNav()
        setupSidebar()
        observeOrientationChanges()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun setupResponsiveLayout() {
        val config = resources.configuration
        isLandscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
        isTablet = resources.getBoolean(R.bool.is_tablet) || 
            (resources.displayMetrics.widthDp >= 600)

        val showSidebar = isLandscape || isTablet
        binding.sidebarContainer.visibility = if (showSidebar) View.VISIBLE else View.GONE
        binding.btnHamburger.visibility = if (showSidebar) View.GONE else View.VISIBLE

        // Update constraint layout weights
        updateLayoutConstraints(showSidebar)
    }

    private fun updateLayoutConstraints(showSidebar: Boolean) {
        val readingPane = binding.readingPaneContainer
        val canvasContainer = binding.canvasContainer
        val sidebar = binding.sidebarContainer

        val params = readingPane.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
        val canvasParams = canvasContainer.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams

        if (showSidebar) {
            // 3-pane: Sidebar | Reading | Canvas (1:1:1)
            params.startToEnd = R.id.sidebarContainer
            params.endToStart = R.id.canvasContainer
            params.horizontalWeight = 1f
            params.matchConstraintDefaultWidth = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.MATCH_CONSTRAINT_SPREAD

            canvasParams.startToEnd = R.id.readingPaneContainer
            canvasParams.horizontalWeight = 1f
            canvasParams.matchConstraintDefaultWidth = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.MATCH_CONSTRAINT_SPREAD
        } else {
            // 2-pane: Reading | Canvas (1:1), no sidebar
            params.startToStart = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
            params.endToStart = R.id.canvasContainer
            params.horizontalWeight = 1f
            params.matchConstraintDefaultWidth = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.MATCH_CONSTRAINT_SPREAD

            canvasParams.startToEnd = R.id.readingPaneContainer
            canvasParams.endToEnd = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
            canvasParams.horizontalWeight = 1f
            canvasParams.matchConstraintDefaultWidth = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.MATCH_CONSTRAINT_SPREAD
        }

        readingPane.requestLayout()
        canvasContainer.requestLayout()
    }

    private fun setupToolbar() {
        val activity = activity as? MainActivity
        activity?.setSupportActionBar(binding.workspaceToolbar)
        binding.workspaceToolbar.setNavigationOnClickListener {
            activity?.onBackPressed()
        }

        // Hamburger click
        binding.btnHamburger.setOnClickListener {
            showSidebarBottomSheet()
        }

        // Toolbar title will be set by MainActivity when loading PDF
    }

    private fun setupBottomNav() {
        navController = (childFragmentManager.findFragmentById(R.id.navHostFragment) as? NavHostFragment)?.navController
        
        binding.bottomNav.setupWithNavController(navController!!)
        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_read -> {
                    // Show reading pane focus
                    true
                }
                R.id.nav_canvas -> {
                    // Show canvas focus
                    true
                }
                R.id.nav_search -> {
                    activity?.let { (it as MainActivity).toggleSearch() }
                    true
                }
                R.id.nav_study -> {
                    (activity as? MainActivity)?.showStudyMode()
                    true
                }
                else -> false
            }
        }
    }

    private fun setupSidebar() {
        sidebarAdapter = SidebarDocumentAdapter { document ->
            (activity as? MainActivity)?.switchToDocument(document)
        }
        binding.sidebarDocumentsRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = sidebarAdapter
        }

        binding.btnAddDocument.setOnClickListener {
            (activity as? MainActivity)?.openPdfPicker()
        }
    }

    private fun observeOrientationChanges() {
        // Orientation changes are handled by Activity recreation
        // We just need to ensure proper state restoration
    }

    private fun showSidebarBottomSheet() {
        val sidebarItems = sidebarAdapter?.items ?: emptyList()
        if (sidebarItems.isEmpty()) return

        val dialog = androidx.appcompat.app.AlertDialog.Builder(requireContext())
            .setTitle("Documents")
            .setItems(sidebarItems.map { it.displayName }.toTypedArray()) { _, which ->
                sidebarItems[which].let { sidebarAdapter?.onItemClick?.invoke(it) }
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.show()
    }

    fun updateSidebarDocuments(project: ProjectCatalogProject) {
        sidebarAdapter?.submitList(project.documents)
        binding.workspaceToolbar.title = "${activity?.getString(R.string.app_name) ?? "Inkfolio"} / ${project.name}"
    }

    fun setCurrentDocument(document: ProjectCatalogDocument) {
        sidebarAdapter?.setSelectedDocument(document.documentId)
    }

    companion object {
        fun newInstance() = WorkspaceFragment()
    }
}

/**
 * Sidebar Document Adapter
 */
class SidebarDocumentAdapter(
    private val onItemClick: (ProjectCatalogDocument) -> Unit
) : RecyclerView.Adapter<SidebarViewHolder>() {

    private var documents: List<ProjectCatalogDocument> = emptyList()
    private var selectedDocId: String? = null

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SidebarViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_sidebar_document, parent, false)
        return SidebarViewHolder(view)
    }

    override fun onBindViewHolder(holder: SidebarViewHolder, position: Int) {
        holder.bind(documents[position])
    }

    override fun getItemCount(): Int = documents.size

    fun submitList(newList: List<ProjectCatalogDocument>) {
        documents = newList
        notifyDataSetChanged()
    }

    fun setSelectedDocument(docId: String) {
        val oldSelected = selectedDocId
        selectedDocId = docId
        if (oldSelected != null) {
            val oldPos = documents.indexOfFirst { it.documentId == oldSelected }
            if (oldPos >= 0) notifyItemChanged(oldPos)
        }
        val newPos = documents.indexOfFirst { it.documentId == docId }
        if (newPos >= 0) notifyItemChanged(newPos)
    }

    var items: List<ProjectCatalogDocument>
        get() = documents
        set(value) {
            documents = value
            notifyDataSetChanged()
        }
}

/**
 * Sidebar ViewHolder
 */
class SidebarViewHolder(view: View) : RecyclerView.ViewHolder(view) {
    private val nameView: android.widget.TextView = view.findViewById(R.id.docName)
    private val indicatorView: View = view.findViewById(R.id.activeIndicator)

    fun bind(document: ProjectCatalogDocument) {
        nameView.text = document.displayName
        val isSelected = indicatorView.tag == document.documentId
        indicatorView.visibility = if (isSelected) View.VISIBLE else View.INVISIBLE
        
        view.setOnClickListener {
            (view.context as? androidx.appcompat.app.AppCompatActivity)?.supportFragmentManager
                ?.findFragmentById(R.id.workspaceFragment) as? WorkspaceFragment
                ?.sidebarAdapter?.onItemClick?.invoke(document)
        }
    }
}