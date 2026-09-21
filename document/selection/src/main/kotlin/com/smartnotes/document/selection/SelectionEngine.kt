package com.smartnotes.document.selection

import com.smartnotes.core.model.PageText
import com.smartnotes.core.model.TextRange

data class SelectionResult(
    val pageIndex: Int,
    val range: TextRange,
    val selectedText: String,
    val characterIndices: List<Int>
)

class SelectionEngine {

    fun select(
        pageText: PageText,
        firstCharacterIndex: Int,
        secondCharacterIndex: Int
    ): SelectionResult {
        require(pageText.text.isNotEmpty()) {
            "Cannot select from an empty page."
        }

        require(firstCharacterIndex in pageText.text.indices) {
            "First character index is outside the page text."
        }

        require(secondCharacterIndex in pageText.text.indices) {
            "Second character index is outside the page text."
        }

        val start = minOf(
            firstCharacterIndex,
            secondCharacterIndex
        )

        val endInclusive = maxOf(
            firstCharacterIndex,
            secondCharacterIndex
        )

        val range = TextRange(
            startCharacter = start,
            endCharacter = endInclusive + 1
        )

        val characters = pageText.characters
            .filter {
                it.characterIndex in start..endInclusive
            }

        require(characters.size == range.length) {
            "Character geometry is incomplete for selected range: " +
                "expected=${range.length}, actual=${characters.size}"
        }

        return SelectionResult(
            pageIndex = pageText.pageIndex,
            range = range,
            selectedText = pageText.text.substring(
                range.startCharacter,
                range.endCharacter
            ),
            characterIndices = characters.map {
                it.characterIndex
            }
        )
    }
}
