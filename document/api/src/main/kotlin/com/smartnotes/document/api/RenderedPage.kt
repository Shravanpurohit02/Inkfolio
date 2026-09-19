package com.smartnotes.document.api

import android.graphics.Bitmap

data class RenderedPage(
    val pageIndex: Int,
    val bitmap: Bitmap,
    val widthPixels: Int,
    val heightPixels: Int,
    val scale: Float
) {
    init {
        require(pageIndex >= 0)
        require(widthPixels > 0)
        require(heightPixels > 0)
        require(scale > 0f)
        require(!bitmap.isRecycled)
        require(bitmap.width == widthPixels)
        require(bitmap.height == heightPixels)
    }
}
