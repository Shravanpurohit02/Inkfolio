package com.smartnotes.core.model

import java.util.UUID

@JvmInline
value class ProjectId(val value: String) {
    companion object {
        fun new(): ProjectId = ProjectId(UUID.randomUUID().toString())
    }
}

@JvmInline
value class DocumentId(val value: String) {
    companion object {
        fun new(): DocumentId = DocumentId(UUID.randomUUID().toString())
    }
}

@JvmInline
value class WorkspaceObjectId(val value: String) {
    companion object {
        fun new(): WorkspaceObjectId = WorkspaceObjectId(UUID.randomUUID().toString())
    }
}

@JvmInline
value class ConnectionId(val value: String) {
    companion object {
        fun new(): ConnectionId = ConnectionId(UUID.randomUUID().toString())
    }
}

@JvmInline
value class StrokeId(val value: String) {
    companion object {
        fun new(): StrokeId = StrokeId(UUID.randomUUID().toString())
    }
}

enum class DocumentType {
    PDF
}

data class Project(
    val id: ProjectId,
    val name: String,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long
)

data class ProjectDocument(
    val id: DocumentId,
    val projectId: ProjectId,
    val displayName: String,
    val sourceUri: String,
    val type: DocumentType,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long
)

data class TextRect(
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double
) {
    init {
        require(left <= right)
        require(top <= bottom)
    }

    val width: Double
        get() = right - left

    val height: Double
        get() = bottom - top
}

data class TextRange(
    val startCharacter: Int,
    val endCharacter: Int
) {
    init {
        require(startCharacter >= 0)
        require(endCharacter >= startCharacter)
    }

    val length: Int
        get() = endCharacter - startCharacter
}

data class CharacterGeometry(
    val characterIndex: Int,
    val codePoint: Int,
    val rect: TextRect
) {
    init {
        require(characterIndex >= 0)
        require(codePoint >= 0)
    }
}

data class PageText(
    val pageIndex: Int,
    val text: String,
    val characters: List<CharacterGeometry>
) {
    init {
        require(pageIndex >= 0)

        require(
            characters.zipWithNext().all { (first, second) ->
                second.characterIndex == first.characterIndex + 1
            }
        )
    }

    companion object {
        val EMPTY = PageText(pageIndex = -1, text = "", characters = emptyList())

        fun isEmpty(pageText: PageText?): Boolean =
            pageText == null || pageText.text.isBlank() || pageText.characters.isEmpty()

        fun hasUsableText(pageText: PageText?): Boolean =
            !isEmpty(pageText) && pageText!!.text.isNotBlank()
    }
}

data class SourceAnchor(
    val documentId: DocumentId,
    val pageIndex: Int,
    val range: TextRange,
    val selectedText: String,
    val rectangles: List<TextRect>,
    val contextBefore: String = "",
    val contextAfter: String = "",
    val textFingerprint: String = ""
) {
    init {
        require(pageIndex >= 0)
        require(selectedText.isNotEmpty())
        require(rectangles.isNotEmpty())
    }
}

enum class WorkspaceObjectType {
    EXCERPT,
    NOTE,
    IMAGE,
    GROUP
}

data class WorkspaceBounds(
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double
) {
    init {
        require(width > 0.0)
        require(height > 0.0)
    }

    val right: Double
        get() = x + width

    val bottom: Double
        get() = y + height
}

data class WorkspaceObject(
    val id: WorkspaceObjectId,
    val projectId: ProjectId,
    val type: WorkspaceObjectType,
    val bounds: WorkspaceBounds,
    val rotationDegrees: Double = 0.0,
    val zIndex: Long = 0L,
    val tags: List<String> = emptyList(),
    val colorTag: Int = 0xFF4285F4.toInt() // Default blue
)

data class Excerpt(
    val objectId: WorkspaceObjectId,
    val sourceAnchor: SourceAnchor,
    val displayText: String
) {
    init {
        require(displayText.isNotEmpty())
    }
}

data class WorkspaceNote(
    val objectId: WorkspaceObjectId,
    val projectId: ProjectId,
    val text: String,
    val sourceAnchor: SourceAnchor? = null,
    val linkedExcerptId: WorkspaceObjectId? = null
) {
    init {
        require(objectId.value.isNotBlank())
        require(projectId.value.isNotBlank())
        require(text.isNotBlank())
        require(sourceAnchor == null || sourceAnchor.documentId.value.isNotBlank())
        require(linkedExcerptId == null || linkedExcerptId.value.isNotBlank())
    }
}

enum class ConnectionType {
    RELATED,
    SUPPORTS,
    CONTRADICTS,
    DERIVED
}

sealed interface WorkspaceConnectionEndpoint {

    data class DocumentSource(
        val documentId: DocumentId,
        val sourceAnchor: SourceAnchor
    ) : WorkspaceConnectionEndpoint {
        init {
            require(documentId.value.isNotBlank())
            require(sourceAnchor.documentId == documentId)
        }
    }

    data class WorkspaceObject(
        val objectId: WorkspaceObjectId
    ) : WorkspaceConnectionEndpoint {
        init {
            require(objectId.value.isNotBlank())
        }
    }

    data class WorkspaceInk(
        val strokeId: StrokeId,
        val pointIndex: Int = -1
    ) : WorkspaceConnectionEndpoint {
        init {
            require(strokeId.value.isNotBlank())
            require(pointIndex >= -1)
        }
    }

    data class WorkspacePoint(
        val x: Float,
        val y: Float
    ) : WorkspaceConnectionEndpoint {
        init {
            require(x.isFinite() && y.isFinite())
        }
    }
}

data class WorkspaceConnection(
    val id: ConnectionId,
    val projectId: ProjectId,
    val from: WorkspaceConnectionEndpoint,
    val to: WorkspaceConnectionEndpoint,
    val type: ConnectionType
) {
    init {
        require(from != to)
    }
}

data class Camera(
    val x: Double = 0.0,
    val y: Double = 0.0,
    val zoom: Double = 1.0
) {
    init {
        require(zoom > 0.0)
    }
}

enum class AnnotationSpace {
    DOCUMENT,
    WORKSPACE
}

enum class InkTool {
    PEN,
    HIGHLIGHTER,
    ERASER
}

data class StrokePoint(
    val x: Float,
    val y: Float,
    val pressure: Float,
    val timestampNanos: Long
) {
    init {
        require(pressure in 0f..1f)
        require(timestampNanos >= 0L)
    }
}

data class Stroke(
    val id: StrokeId,
    val points: List<StrokePoint>,
    val tool: InkTool,
    val width: Float,
    val opacity: Float,
    val colorArgb: Int,
    val coordinateSpace: AnnotationSpace
) {
    init {
        require(points.isNotEmpty())
        require(width > 0f)
        require(opacity in 0f..1f)
    }
}

data class Annotation(
    val id: String,
    val projectId: ProjectId,
    val documentId: DocumentId?,
    val space: AnnotationSpace,
    val strokeIds: List<StrokeId>,
    val createdAtEpochMillis: Long
)

data class AnchorRecoveryCandidate(
    val anchor: SourceAnchor,
    val score: Double,
    val method: RecoveryMethod
)

enum class RecoveryMethod {
    EXACT_CHARACTER_RANGE,
    TEXT_MATCH,
    CONTEXT_MATCH,
    GEOMETRY_MATCH,
    SEARCH_MATCH
}
