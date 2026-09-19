package com.smartnotes.document.api

import com.smartnotes.core.model.TextRange
import com.smartnotes.core.model.TextRect

data class DocumentSearchHit(
    val pageIndex: Int,
    val range: TextRange,
    val text: String,
    val rectangles: List<TextRect>
) {
    init {
        require(pageIndex >= 0)
        require(text.isNotEmpty())
        require(rectangles.isNotEmpty())
    }
}
