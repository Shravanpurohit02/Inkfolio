package com.smartnotes.documentworkspace.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.smartnotes.documentworkspace.MainActivity
import com.smartnotes.documentworkspace.R
import com.smartnotes.documentworkspace.databinding.FragmentProjectsOverviewBinding
import com.smartnotes.documentworkspace.databinding.ItemProjectCardBinding
import com.smartnotes.documentworkspace.persistence.ProjectCatalogPersistence
import com.smartnotes.documentworkspace.persistence.ProjectCatalogProject
import kotlinx.coroutines.launch

class ProjectsOverviewFragment : Fragment() {

    private var _binding: FragmentProjectsOverviewBinding? = null
    private val binding get() = _binding!!
    private var adapter: ProjectAdapter? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentProjectsOverviewBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupRecyclerView()
        setupFab()
        loadProjects()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun setupRecyclerView() {
        adapter = ProjectAdapter { project ->
            openProject(project)
        }
        binding.projectsRecyclerView.apply {
            layoutManager = GridLayoutManager(requireContext(), spanCount())
            adapter = adapter
        }
    }

    private fun spanCount(): Int {
        val screenWidth = resources.displayMetrics.widthPixels
        val cardWidth = resources.getDimensionPixelSize(R.dimen.project_card_width)
        val spacing = resources.getDimensionPixelSize(R.dimen.spacing_sm) * 2
        val availableWidth = screenWidth - spacing
        return maxOf(1, availableWidth / (cardWidth + spacing))
    }

    private fun setupFab() {
        binding.fabImportPdf.setOnClickListener {
            val activity = activity as? MainActivity
            activity?.openPdfPicker()
        }
    }

    private fun loadProjects() {
        lifecycleScope.launch {
            val catalog = ProjectCatalogPersistence(requireContext())
            val projects = catalog.listProjects() ?: emptyList()
            
            requireActivity().runOnUiThread {
                updateUI(projects)
            }
        }
    }

    private fun updateUI(projects: List<ProjectCatalogProject>) {
        if (projects.isEmpty()) {
            binding.projectsRecyclerView.visibility = View.GONE
            binding.emptyStateContainer.visibility = View.VISIBLE
        } else {
            binding.projectsRecyclerView.visibility = View.VISIBLE
            binding.emptyStateContainer.visibility = View.GONE
            adapter?.submitList(projects)
        }
    }

    private fun openProject(project: ProjectCatalogProject) {
        val activity = activity as? MainActivity
        activity?.run {
            if (project.documents.isNotEmpty()) {
                val doc = project.documents[0]
                val projectId = com.smartnotes.core.model.ProjectId(project.id)
                val documentId = com.smartnotes.core.model.DocumentId(doc.documentId)
                openPdf(projectId, documentId, doc.sourceUri, doc.displayName)
            }
        }
    }

    companion object {
        fun newInstance() = ProjectsOverviewFragment()
    }
}

/**
 * ViewHolder for Project Cards using ViewBinding
 */
class ProjectViewHolder(private val binding: ItemProjectCardBinding) : 
    RecyclerView.ViewHolder(binding.root) {

    fun bind(project: ProjectCatalogProject) {
        binding.projectTitle.text = project.name
        val count = project.documents.size
        binding.projectDocCount.text = binding.root.context.getString(
            if (count == 1) R.string.projects_document_count_one else R.string.projects_document_count_other,
            count
        )
        binding.projectBanner.setBackgroundColor(projectBannerColor(project.id))
        
        binding.root.setOnClickListener { 
            (binding.root.context as? MainActivity)?.let { 
                // Click handled by adapter
            }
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
        return colors[hash.absoluteValue % colors.size]
    }
}

/**
 * Adapter for Project Cards
 */
class ProjectAdapter(
    private val onClick: (ProjectCatalogProject) -> Unit
) : RecyclerView.Adapter<ProjectViewHolder>() {

    private var projects: List<ProjectCatalogProject> = emptyList()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ProjectViewHolder {
        val binding = ItemProjectCardBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ProjectViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ProjectViewHolder, position: Int) {
        holder.bind(projects[position])
        holder.itemView.setOnClickListener { onClick(projects[position]) }
    }

    override fun getItemCount(): Int = projects.size

    fun submitList(newList: List<ProjectCatalogProject>) {
        projects = newList
        notifyDataSetChanged()
    }
}