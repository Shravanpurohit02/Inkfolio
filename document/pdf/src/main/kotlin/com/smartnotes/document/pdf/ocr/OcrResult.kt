package com.smartnotes.document.pdf.ocr

import com.smartnotes.core.model.TextRect

data class OcrCharacter(
    val codePoint: Int,
    val rect: TextRect,
    val confidence: Float,
    val priority: Int
)

data class OcrLine(
    val characters: List<OcrCharacter>
)
