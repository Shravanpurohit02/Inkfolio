package com.smartnotes.documentworkspace.workspace

import com.smartnotes.core.model.DocumentId
import com.smartnotes.core.model.PageText
import com.smartnotes.core.model.SourceAnchor
import com.smartnotes.core.model.TextRect
import com.smartnotes.document.selection.SelectionResult
import java.security.MessageDigest

object SourceAnchorFactory {

    fun create(
        documentId: DocumentId,
        pageText: PageText,
        selection: SelectionResult
    ): SourceAnchor {
        require(selection.pageIndex == pageText.pageIndex) {
            "Selection page does not match page text."
        }

        val start = selection.range.startCharacter
        val end = selection.range.endCharacter

        require(start >= 0) {
            "Selection start must not be negative."
        }

        require(end <= pageText.text.length) {
            "Selection end exceeds page text."
        }

        val selectedCharacters =
            pageText.characters.filter {
                it.characterIndex in start until end
            }

        require(
            selectedCharacters.size == selection.range.length
        ) {
            "Selection geometry is incomplete."
        }

        val rectangles =
            selectedCharacters
                .map { it.rect }
                .filter {
                    it.width > 0.0 &&
                        it.height > 0.0
                }

        require(rectangles.isNotEmpty()) {
            "Selection has no usable geometry."
        }

        val contextWindow = 80

        val contextBeforeStart =
            maxOf(
                0,
                start - contextWindow
            )

        val contextAfterEnd =
            minOf(
                pageText.text.length,
                end + contextWindow
            )

        val contextBefore =
            pageText.text.substring(
                contextBeforeStart,
                start
            )

        val contextAfter =
            pageText.text.substring(
                end,
                contextAfterEnd
            )

        return SourceAnchor(
            documentId = documentId,
            pageIndex = selection.pageIndex,
            range = selection.range,
            selectedText = selection.selectedText,
            rectangles = mergeAdjacentRectangles(rectangles),
            contextBefore = contextBefore,
            contextAfter = contextAfter,
            textFingerprint = sha256(
                selection.selectedText
            )
        )
    }

    private fun mergeAdjacentRectangles(
        rectangles: List<TextRect>
    ): List<TextRect> {
        if (rectangles.isEmpty()) {
            return emptyList()
        }

        val result =
            ArrayList<TextRect>()

        var current =
            rectangles.first()

        rectangles.drop(1).forEach { next ->
            val sameLine =
                kotlin.math.abs(
                    next.top - current.top
                ) <=
                    maxOf(
                        current.height,
                        next.height
                    ) * 0.75

            val touching =
                next.left <= current.right +
                    maxOf(
                        current.height,
                        next.height
                    ) * 0.5

            if (sameLine && touching) {
                current =
                    TextRect(
                        left =
                            minOf(
                                current.left,
                                next.left
                            ),
                        top =
                            minOf(
                                current.top,
                                next.top
                            ),
                        right =
                            maxOf(
                                current.right,
                                next.right
                            ),
                        bottom =
                            maxOf(
                                current.bottom,
                                next.bottom
                            )
                    )
            } else {
                result += current
                current = next
            }
        }

        result += current

        return result
    }

    private fun sha256(
        value: String
    ): String {
        val digest =
            MessageDigest.getInstance(
                "SHA-256"
            )

        return digest
            .digest(
                value.toByteArray(
                    Charsets.UTF_8
                )
            )
            .joinToString("") {
                "%02x".format(it)
            }
    }
}
