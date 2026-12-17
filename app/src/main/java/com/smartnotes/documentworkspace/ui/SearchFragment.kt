package com.smartnotes.documentworkspace.ui

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.smartnotes.documentworkspace.MainActivity
import com.smartnotes.documentworkspace.R
import com.smartnotes.documentworkspace.databinding.FragmentSearchBinding
import com.smartnotes.document.api.DocumentSearchHit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class SearchFragment : Fragment() {

    private var _binding: FragmentSearchBinding? = null
    private val binding get() = _binding!!
    private var activity: MainActivity? = null
    private var adapter: SearchResultAdapter? = null
    private var searchJob: kotlinx.coroutines.Job? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSearchBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        activity = requireActivity() as MainActivity
        setupSearchInput()
        setupRecyclerView()
    }

    override fun onResume() {
        super.onResume()
        // Focus search input when fragment becomes visible
        binding.searchInput.requestFocus()
        val imm = requireContext().getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.showSoftInput(binding.searchInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        searchJob?.cancel()
        _binding = null
    }

    private fun setupSearchInput() {
        val searchInput = binding.searchInput
        val searchCloseButton = binding.searchCloseButton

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
                    clearSearch()
                } else {
                    performSearch(s.toString())
                }
            }
        })

        searchCloseButton.setOnClickListener {
            clearSearch()
            activity?.onBackPressed()
        }
    }

    private fun setupRecyclerView() {
        adapter = SearchResultAdapter { result ->
            // Navigate to the document page with the search result
            (activity as? MainActivity)?.focusSearchResult(result)
        }
        binding.searchResultsRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = adapter
        }
    }

    private fun performSearch(query: String) {
        if (query.isBlank() || activity?.documentHandle == null) {
            showEmptyState(true)
            binding.searchResultsText.text = getString(R.string.search_no_results)
            return
        }

        searchJob?.cancel()
        searchJob = lifecycleScope.launch {
            try {
                val results = activity?.documentEngine?.search(activity!!.documentHandle!!, query)
                if (results != null) {
                    requireActivity().runOnUiThread {
                        updateSearchUI(results)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("SearchFragment", "Search failed", e)
                requireActivity().runOnUiThread {
                    binding.searchResultsText.text = getString(R.string.search_failed)
                    showEmptyState(true)
                }
            }
        }
    }

    private fun updateSearchUI(results: List<DocumentSearchHit>) {
        if (results.isEmpty()) {
            binding.searchResultsText.text = getString(R.string.search_no_matches, binding.searchInput.text.toString())
            showEmptyState(true)
        } else {
            binding.searchResultsText.text = getString(R.string.search_results_count, results.size)
            showEmptyState(false)
        }
        adapter?.submitList(results)
    }

    private fun clearSearch() {
        binding.searchInput.text.clear()
        binding.searchResultsText.text = getString(R.string.search_no_results)
        adapter?.submitList(emptyList())
        showEmptyState(true)
    }

    private fun showEmptyState(show: Boolean) {
        binding.searchEmptyState.visibility = if (show) View.VISIBLE else View.GONE
        binding.searchResultsRecycler.visibility = if (show) View.GONE else View.VISIBLE
    }
}

/**
 * Adapter for search results
 */
class SearchResultAdapter(
    private val onItemClick: (DocumentSearchHit) -> Unit
) : androidx.recyclerview.widget.RecyclerView.Adapter<SearchResultAdapter.SearchResultViewHolder>() {

    private var results: List<DocumentSearchHit> = emptyList()

    override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): SearchResultViewHolder {
        val view = android.view.LayoutInflater.from(parent.context)
            .inflate(R.layout.item_search_result, parent, false)
        return SearchResultViewHolder(view)
    }

    override fun onBindViewHolder(holder: SearchResultViewHolder, position: Int) {
        holder.bind(results[position])
    }

    override fun getItemCount(): Int = results.size

    fun submitList(newResults: List<DocumentSearchHit>) {
        results = newResults
        notifyDataSetChanged()
    }

    inner class SearchResultViewHolder(view: android.view.View) : androidx.recyclerview.widget.RecyclerView.ViewHolder(view) {
        private val pageText: android.widget.TextView = view.findViewById(R.id.resultPage)
        private val contextText: android.widget.TextView = view.findViewById(R.id.resultContext)
        private val highlightView: android.view.View = view.findViewById(R.id.resultHighlight)

        fun bind(result: DocumentSearchHit) {
            pageText.text = "${itemView.context.getString(R.string.search_result_page)} ${result.pageIndex + 1}"
            
            // Show the matched text
            contextText.text = result.text
            
            // Highlight the matched text
            val spannable = android.text.SpannableString(result.text)
            spannable.setSpan(
                android.text.style.BackgroundColorSpan(
                    itemView.context.getColor(R.color.search_match_bg)
                ),
                0, result.text.length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            contextText.text = spannable

            itemView.setOnClickListener { onItemClick(result) }
        }
    }
}