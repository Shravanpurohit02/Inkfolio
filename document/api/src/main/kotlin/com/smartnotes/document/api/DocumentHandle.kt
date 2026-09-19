package com.smartnotes.document.api

@JvmInline
value class DocumentHandle(
    val id: String
) {
    init {
        require(id.isNotBlank())
    }
}
