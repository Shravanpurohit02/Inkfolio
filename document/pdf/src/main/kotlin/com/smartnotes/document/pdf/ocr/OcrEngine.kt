package com.smartnotes.document.pdf.ocr

import android.graphics.Bitmap
import com.smartnotes.core.model.PageText

interface OcrEngine {

    suspend fun recognize(
        bitmap: Bitmap,
        pageIndex: Int,
        coordinateScaleX: Double,
        coordinateScaleY: Double
    ): PageText

    fun close()
}
