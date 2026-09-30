package com.smartnotes.document.api

import com.smartnotes.core.model.PageText
import com.smartnotes.core.model.TextRange
import com.smartnotes.core.model.TextRect

interface DocumentEngine {

    suspend fun open(source: DocumentSource): DocumentHandle

    suspend fun close(document: DocumentHandle)

    suspend fun pageCount(document: DocumentHandle): Int

    suspend fun pageSizes(
        document: DocumentHandle
    ): List<PageSize>


    suspend fun render(
        document: DocumentHandle,
        pageIndex: Int,
        viewport: RenderViewport
    ): RenderedPage

    suspend fun extractText(
        document: DocumentHandle,
        pageIndex: Int
    ): PageText

    suspend fun search(
        document: DocumentHandle,
        query: String
    ): List<DocumentSearchHit>

    suspend fun geometry(
        document: DocumentHandle,
        pageIndex: Int,
        range: TextRange
    ): List<TextRect>
}
