package com.smartnotes.documentworkspace.ui

import android.content.res.Configuration
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import androidx.appcompat.app.AppCompatActivity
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
        isLandscape = ResponsiveHelper.isLandscape(requireContext())
        isTablet = ResponsiveHelper.isTablet(requireContext())

        val showSidebar = isLandscape || isTablet
        binding.sidebarContainer.visibility = if (showSidebar) View.VISIBLE else View.GONE
        binding.btnHamburger.visibility = if (showSidebar) View.GONE else View.VISIBLE

        // Adjust bottom nav height based on device class
        val navHeight = if (isTablet) 64 else 56
        binding.bottomNav.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            navHeight
        )
        binding.bottomNav.setPadding(0, if (isTablet) 12 else 8, 0, if (isTablet) 12 else 8)
    }

    private fun setupToolbar() {
        val activity = activity as? AppCompatActivity
        activity?.setSupportActionBar(binding.workspaceToolbar)
        binding.workspaceToolbar.setNavigationOnClickListener {
            activity?.onBackPressed()
        }

        binding.btnHamburger.setOnClickListener {
            showSidebarBottomSheet()
        }
    }

    private fun setupBottomNav() {
        navController = (childFragmentManager.findFragmentById(R.id.navHostFragment) as? NavHostFragment)?.navController

        binding.bottomNav.setupWithNavController(navController!!)
        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_read -> {
                    true
                }
                R.id.nav_canvas -> {
                    true
                }
                R.id.nav_search -> {
                    (activity as? MainActivity)?.toggleSearch()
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
        val appName = activity?.getString(R.string.app_name) ?: "Inkfolio"
        binding.workspaceToolbar.title = "$appName / ${project.name}"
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
    val onItemClick: (ProjectCatalogDocument) -> Unit
) : RecyclerView.Adapter<SidebarViewHolder>() {

    private var documents: List<ProjectCatalogDocument> = emptyList()
    private var selectedDocId: String? = null

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SidebarViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_sidebar_document, parent, false)
        return SidebarViewHolder(view, onItemClick)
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
class SidebarViewHolder(view: View, private val onItemClick: (ProjectCatalogDocument) -> Unit) : RecyclerView.ViewHolder(view) {
    private val nameView: android.widget.TextView = view.findViewById(R.id.docName)
    private val indicatorView: View = view.findViewById(R.id.activeIndicator)

    fun bind(document: ProjectCatalogDocument) {
        nameView.text = document.displayName
        val isSelected = indicatorView.tag == document.documentId
        indicatorView.visibility = if (isSelected) View.VISIBLE else View.INVISIBLE

        itemView.setOnClickListener {
            onItemClick(document)
        }
    }
}
