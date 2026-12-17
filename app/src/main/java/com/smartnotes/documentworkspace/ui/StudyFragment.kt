package com.smartnotes.documentworkspace.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.smartnotes.documentworkspace.MainActivity
import com.smartnotes.documentworkspace.R
import com.smartnotes.documentworkspace.databinding.FragmentStudyBinding
import com.smartnotes.documentworkspace.persistence.PersistedWorkspaceObject
import com.smartnotes.core.model.WorkspaceObjectType
import kotlinx.coroutines.launch

class StudyFragment : Fragment() {

    private var _binding: FragmentStudyBinding? = null
    private val binding get() = _binding!!
    private var activity: MainActivity? = null
    private var excerpts: List<PersistedWorkspaceObject> = emptyList()
    private var currentCardIndex = 0
    private var isFlipped = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentStudyBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        activity = requireActivity() as MainActivity
        setupStudyMode()
        setupNavigation()
    }

    override fun onResume() {
        super.onResume()
        refreshExcerpts()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun setupStudyMode() {
        refreshExcerpts()
    }

    private fun refreshExcerpts() {
        val workspaceItems = activity?.workspaceView?.exportPersistenceState() ?: emptyList()
        excerpts = workspaceItems.filter { it.type == WorkspaceObjectType.EXCERPT }

        if (excerpts.isEmpty()) {
            showEmptyState()
        } else {
            showFlashcard()
        }
    }

    private fun showEmptyState() {
        binding.flashcardContainer.removeAllViews()
        val emptyView = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }

        emptyView.addView(
            TextView(requireContext()).apply {
                text = getString(R.string.study_empty_title)
                textSize = 24f
                setTextColor(requireContext().getColor(R.color.screenSecondaryTextColor))
                gravity = android.view.Gravity.CENTER
                setPadding(0, dp(24), 0, dp(8))
            }
        )

        emptyView.addView(
            TextView(requireContext()).apply {
                text = getString(R.string.study_empty_subtitle)
                textSize = 16f
                setTextColor(requireContext().getColor(R.color.screenSecondaryTextColor))
                gravity = android.view.Gravity.CENTER
            }
        )

        binding.flashcardContainer.addView(emptyView)
        binding.studyCounter.text = getString(R.string.study_counter, 0, 0)
        binding.prevCardButton.isEnabled = false
        binding.nextCardButton.isEnabled = false
        binding.flipCardButton.isEnabled = false
    }

    private fun showFlashcard() {
        binding.flashcardContainer.removeAllViews()
        currentCardIndex = currentCardIndex.coerceIn(0, excerpts.size - 1)
        isFlipped = false
        renderCard()
        updateCounter()
        updateNavigationButtons()
    }

    private fun renderCard() {
        val item = excerpts[currentCardIndex]
        val anchor = item.excerpt?.sourceAnchor
        val pageNum = anchor?.pageIndex?.plus(1) ?: 0
        val displayText = item.excerpt?.displayText ?: ""

        val card = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(32), dp(24), dp(32))
            background = createCardBackground()
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.Gravity.CENTER
            ).apply {
                setMargins(dp(16), dp(16), dp(16), dp(16))
            }
        }

        card.setOnClickListener {
            isFlipped = !isFlipped
            renderCard()
        }

        if (!isFlipped) {
            // Front: Question/Excerpt text
            card.addView(
                TextView(requireContext()).apply {
                    text = displayText
                    textSize = 20f
                    setTextColor(requireContext().getColor(R.color.screenTextColor))
                    gravity = android.view.Gravity.CENTER
                    setLineSpacing(dp(8).toFloat(), 1.4f)
                }
            )
            card.addView(
                TextView(requireContext()).apply {
                    text = getString(R.string.study_tap_to_reveal)
                    textSize = 14f
                    setTextColor(requireContext().getColor(R.color.screenSecondaryTextColor))
                    gravity = android.view.Gravity.CENTER
                    setPadding(0, dp(16), 0, 0)
                }
            )
        } else {
            // Back: Source info + jump button
            card.addView(
                TextView(requireContext()).apply {
                    text = getString(R.string.study_source_page, pageNum)
                    textSize = 16f
                    setTextColor(requireContext().getColor(R.color.screenTextColor))
                    gravity = android.view.Gravity.CENTER
                    setPadding(0, 0, 0, dp(16))
                }
            )

            card.addView(
                Button(requireContext()).apply {
                    text = getString(R.string.study_jump_to_source)
                    isAllCaps = false
                    textSize = 15f
                    minHeight = dp(48)
                    setPadding(dp(24), dp(12), dp(24), dp(12))
                    setOnClickListener {
                        if (activity?.documentHandle != null && anchor != null) {
                            activity?.documentViewport?.scrollToPage(anchor.pageIndex)
                            activity?.showWorkspace()
                        }
                    }
                }
            )
        }

        binding.flashcardContainer.addView(card)
    }

    private fun createCardBackground(): android.graphics.drawable.Drawable {
        val colors = intArrayOf(
            if (isFlipped) requireContext().getColor(R.color.screenSurfaceColor) else requireContext().getColor(R.color.screenElevatedSurfaceColor),
            if (isFlipped) requireContext().getColor(R.color.screenSurfaceColor) else requireContext().getColor(R.color.screenElevatedSurfaceColor)
        )
        return android.graphics.drawable.GradientDrawable().apply {
            orientation = android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM
            setColors(colors)
            setCornerRadius(dp(20).toFloat())
            setStroke(dp(1), requireContext().getColor(R.color.screenBorderColor))
        }
    }

    private fun updateCounter() {
        binding.studyCounter.text = getString(R.string.study_counter, currentCardIndex + 1, excerpts.size)
    }

    private fun updateNavigationButtons() {
        binding.prevCardButton.isEnabled = currentCardIndex > 0
        binding.nextCardButton.isEnabled = currentCardIndex < excerpts.size - 1
        binding.flipCardButton.isEnabled = excerpts.isNotEmpty()
    }

    private fun setupNavigation() {
        binding.prevCardButton.setOnClickListener {
            if (currentCardIndex > 0) {
                currentCardIndex--
                isFlipped = false
                renderCard()
                updateCounter()
                updateNavigationButtons()
            }
        }

        binding.flipCardButton.setOnClickListener {
            isFlipped = !isFlipped
            renderCard()
        }

        binding.nextCardButton.setOnClickListener {
            if (currentCardIndex < excerpts.size - 1) {
                currentCardIndex++
                isFlipped = false
                renderCard()
                updateCounter()
                updateNavigationButtons()
            }
        }

        binding.backToWorkspaceButton.setOnClickListener {
            activity?.showWorkspace()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}