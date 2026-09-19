package com.smartnotes.document.api

data class DocumentSource(
    val uri: String,
    val displayName: String
) {
    init {
        require(uri.isNotBlank())
        require(displayName.isNotBlank())
    }
}
