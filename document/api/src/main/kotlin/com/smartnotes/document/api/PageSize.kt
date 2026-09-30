package com.smartnotes.document.api

data class PageSize(
    val pageIndex: Int,
    val widthPixels: Int,
    val heightPixels: Int
) {
    init {
        require(pageIndex >= 0)
        require(widthPixels > 0)
        require(heightPixels > 0)
    }
}
