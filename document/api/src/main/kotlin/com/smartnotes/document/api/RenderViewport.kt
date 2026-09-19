package com.smartnotes.document.api

data class RenderViewport(
    val widthPixels: Int,
    val heightPixels: Int,
    val scale: Float,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f
) {
    init {
        require(widthPixels > 0)
        require(heightPixels > 0)
        require(scale > 0f)
        require(offsetX.isFinite())
        require(offsetY.isFinite())
    }
}
