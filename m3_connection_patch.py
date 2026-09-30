from pathlib import Path
import shutil
import re

ROOT = Path.cwd()

def exact_replace(path, old, new):
    text = path.read_text()
    count = text.count(old)
    if count != 1:
        raise SystemExit(
            f"{path}: expected 1 exact occurrence, found {count}"
        )
    backup(path)
    path.write_text(text.replace(old, new))

def regex_replace(path, pattern, replacement, flags=0):
    text = path.read_text()
    matches = list(re.finditer(pattern, text, flags))
    if len(matches) != 1:
        raise SystemExit(
            f"{path}: expected 1 regex match, found {len(matches)}"
        )
    backup(path)
    path.write_text(
        text[:matches[0].start()] +
        re.sub(pattern, replacement, text[matches[0].start():matches[0].end()], count=1, flags=flags) +
        text[matches[0].end():]
    )

backups = set()

def backup(path):
    if path not in backups:
        shutil.copy2(
            path,
            path.with_suffix(path.suffix + ".m3-connection-backup")
        )
        backups.add(path)

# ------------------------------------------------------------------
# DOMAIN
# ------------------------------------------------------------------

domain = ROOT / "core/model/src/main/kotlin/com/smartnotes/core/model/Domain.kt"

old_domain = '''data class WorkspaceConnection(
    val id: ConnectionId,
    val projectId: ProjectId,
    val fromObjectId: WorkspaceObjectId,
    val documentId: DocumentId,
    val sourceAnchor: SourceAnchor,
    val type: ConnectionType
) {
    init {
        require(fromObjectId.value.isNotBlank())
        require(documentId.value.isNotBlank())
        require(sourceAnchor.documentId == documentId)
    }
}
'''

new_domain = '''sealed interface WorkspaceConnectionTarget {

    data class DocumentSource(
        val documentId: DocumentId,
        val sourceAnchor: SourceAnchor
    ) : WorkspaceConnectionTarget {
        init {
            require(documentId.value.isNotBlank())
            require(sourceAnchor.documentId == documentId)
        }
    }

    data class WorkspaceObject(
        val objectId: WorkspaceObjectId
    ) : WorkspaceConnectionTarget {
        init {
            require(objectId.value.isNotBlank())
        }
    }
}

data class WorkspaceConnection(
    val id: ConnectionId,
    val projectId: ProjectId,
    val fromObjectId: WorkspaceObjectId,
    val target: WorkspaceConnectionTarget,
    val type: ConnectionType
) {
    init {
        require(fromObjectId.value.isNotBlank())
    }
}
'''

exact_replace(domain, old_domain, new_domain)

# ------------------------------------------------------------------
# PERSISTENCE
# ------------------------------------------------------------------

persistence = ROOT / "app/src/main/java/com/smartnotes/documentworkspace/persistence/WorkspacePersistence.kt"

exact_replace(
    persistence,
'''import com.smartnotes.core.model.WorkspaceConnection
import com.smartnotes.core.model.WorkspaceObjectId
''',
'''import com.smartnotes.core.model.WorkspaceConnection
import com.smartnotes.core.model.WorkspaceConnectionTarget
import com.smartnotes.core.model.WorkspaceObjectId
'''
)

exact_replace(
    persistence,
'''data class PersistedWorkspaceConnection(
    val id: ConnectionId,
    val projectId: ProjectId,
    val fromObjectId: WorkspaceObjectId,
    val documentId: DocumentId,
    val sourceAnchor: SourceAnchor,
    val type: ConnectionType
)
''',
'''data class PersistedWorkspaceConnection(
    val id: ConnectionId,
    val projectId: ProjectId,
    val fromObjectId: WorkspaceObjectId,
    val target: WorkspaceConnectionTarget,
    val type: ConnectionType
)
'''
)

exact_replace(
    persistence,
'''private const val VERSION = 3
''',
'''private const val VERSION = 4
'''
)

exact_replace(
    persistence,
'''private const val KEY_CONNECTION_DOCUMENT_ID = "connectionDocumentId"
private const val KEY_CONNECTION_TYPE = "connectionType"
private const val KEY_CONNECTION_ANCHOR = "connectionAnchor"
''',
'''private const val KEY_CONNECTION_DOCUMENT_ID = "connectionDocumentId"
private const val KEY_CONNECTION_TYPE = "connectionType"
private const val KEY_CONNECTION_ANCHOR = "connectionAnchor"
private const val KEY_CONNECTION_TARGET_TYPE = "connectionTargetType"
private const val KEY_CONNECTION_TARGET_OBJECT_ID = "connectionTargetObjectId"
'''
)

save_pattern = re.compile(
r'''            connectionJson\.put\(KEY_CONNECTION_ID, connection\.id\.value\)
            connectionJson\.put\(KEY_CONNECTION_PROJECT_ID, connection\.projectId\.value\)
            connectionJson\.put\(KEY_CONNECTION_FROM_OBJECT_ID, connection\.fromObjectId\.value\)
            connectionJson\.put\(KEY_CONNECTION_DOCUMENT_ID, connection\.documentId\.value\)
            connectionJson\.put\(KEY_CONNECTION_TYPE, connection\.type\.name\)
            connectionJson\.put\(
                KEY_CONNECTION_ANCHOR,
                encodeAnchor\(connection\.sourceAnchor\)
            \)

            connections\.put\(connectionJson\)''',
re.MULTILINE
)

save_replacement = '''            connectionJson.put(
                KEY_CONNECTION_ID,
                connection.id.value
            )
            connectionJson.put(
                KEY_CONNECTION_PROJECT_ID,
                connection.projectId.value
            )
            connectionJson.put(
                KEY_CONNECTION_FROM_OBJECT_ID,
                connection.fromObjectId.value
            )
            connectionJson.put(
                KEY_CONNECTION_TYPE,
                connection.type.name
            )

            when (val target = connection.target) {
                is WorkspaceConnectionTarget.DocumentSource -> {
                    connectionJson.put(
                        KEY_CONNECTION_TARGET_TYPE,
                        "DOCUMENT_SOURCE"
                    )
                    connectionJson.put(
                        KEY_CONNECTION_DOCUMENT_ID,
                        target.documentId.value
                    )
                    connectionJson.put(
                        KEY_CONNECTION_ANCHOR,
                        encodeAnchor(target.sourceAnchor)
                    )
                }

                is WorkspaceConnectionTarget.WorkspaceObject -> {
                    connectionJson.put(
                        KEY_CONNECTION_TARGET_TYPE,
                        "WORKSPACE_OBJECT"
                    )
                    connectionJson.put(
                        KEY_CONNECTION_TARGET_OBJECT_ID,
                        target.objectId.value
                    )
                }
            }

            connections.put(connectionJson)'''

regex_replace(
    persistence,
    save_pattern.pattern,
    save_replacement,
    re.MULTILINE
)

exact_replace(
    persistence,
'''            version == 1 ||
                version == 2 ||
                version == VERSION
''',
'''            version == 1 ||
                version == 2 ||
                version == 3 ||
                version == VERSION
'''
)

load_pattern = re.compile(
r'''                val connectionDocumentId = DocumentId\(
                    connectionJson\.getString\(KEY_CONNECTION_DOCUMENT_ID\)
                \)

                require\(connectionDocumentId == documentId\) \{
                    "Connection document does not match active document"
                \}

                val anchor = decodeAnchor\(
                    connectionJson\.getJSONObject\(KEY_CONNECTION_ANCHOR\),
                    connectionDocumentId
                \)

                val type = ConnectionType\.valueOf\(
                    connectionJson\.getString\(KEY_CONNECTION_TYPE\)
                \)

                connections \+= PersistedWorkspaceConnection\(
                    id = ConnectionId\(
                        connectionJson\.getString\(KEY_CONNECTION_ID\)
                    \),
                    projectId = ProjectId\(
                        connectionJson\.getString\(KEY_CONNECTION_PROJECT_ID\)
                    \),
                    fromObjectId = WorkspaceObjectId\(
                        connectionJson\.getString\(KEY_CONNECTION_FROM_OBJECT_ID\)
                    \),
                    documentId = connectionDocumentId,
                    sourceAnchor = anchor,
                    type = type
                \)''',
re.MULTILINE
)

load_replacement = '''                val type = ConnectionType.valueOf(
                    connectionJson.getString(KEY_CONNECTION_TYPE)
                )

                val target =
                    if (version >= 4) {
                        when (
                            connectionJson.getString(
                                KEY_CONNECTION_TARGET_TYPE
                            )
                        ) {
                            "DOCUMENT_SOURCE" -> {
                                val connectionDocumentId =
                                    DocumentId(
                                        connectionJson.getString(
                                            KEY_CONNECTION_DOCUMENT_ID
                                        )
                                    )

                                require(
                                    connectionDocumentId == documentId
                                ) {
                                    "Connection document does not match active document"
                                }

                                WorkspaceConnectionTarget.DocumentSource(
                                    documentId =
                                        connectionDocumentId,
                                    sourceAnchor =
                                        decodeAnchor(
                                            connectionJson.getJSONObject(
                                                KEY_CONNECTION_ANCHOR
                                            ),
                                            connectionDocumentId
                                        )
                                )
                            }

                            "WORKSPACE_OBJECT" -> {
                                WorkspaceConnectionTarget.WorkspaceObject(
                                    objectId =
                                        WorkspaceObjectId(
                                            connectionJson.getString(
                                                KEY_CONNECTION_TARGET_OBJECT_ID
                                            )
                                        )
                                )
                            }

                            else -> {
                                error(
                                    "Unsupported connection target type"
                                )
                            }
                        }
                    } else {
                        val connectionDocumentId =
                            DocumentId(
                                connectionJson.getString(
                                    KEY_CONNECTION_DOCUMENT_ID
                                )
                            )

                        require(
                            connectionDocumentId == documentId
                        ) {
                            "Connection document does not match active document"
                        }

                        WorkspaceConnectionTarget.DocumentSource(
                            documentId =
                                connectionDocumentId,
                            sourceAnchor =
                                decodeAnchor(
                                    connectionJson.getJSONObject(
                                        KEY_CONNECTION_ANCHOR
                                    ),
                                    connectionDocumentId
                                )
                        )
                    }

                connections += PersistedWorkspaceConnection(
                    id =
                        ConnectionId(
                            connectionJson.getString(
                                KEY_CONNECTION_ID
                            )
                        ),
                    projectId =
                        ProjectId(
                            connectionJson.getString(
                                KEY_CONNECTION_PROJECT_ID
                            )
                        ),
                    fromObjectId =
                        WorkspaceObjectId(
                            connectionJson.getString(
                                KEY_CONNECTION_FROM_OBJECT_ID
                            )
                        ),
                    target = target,
                    type = type
                )'''

regex_replace(
    persistence,
    load_pattern.pattern,
    load_replacement,
    re.MULTILINE
)

# ------------------------------------------------------------------
# WORKSPACE VIEW
# ------------------------------------------------------------------

workspace = ROOT / "app/src/main/java/com/smartnotes/documentworkspace/workspace/WorkspaceView.kt"

exact_replace(
    workspace,
'''    fun findConnectionHandleAt(
        viewX: Float,
        viewY: Float
    ): WorkspaceObjectId? {
''',
'''    fun findWorkspaceObjectAt(
        viewX: Float,
        viewY: Float
    ): WorkspaceObjectId? {
        return findObject(
            viewX,
            viewY
        )?.objectModel?.id
    }

    fun findConnectionHandleAt(
        viewX: Float,
        viewY: Float
    ): WorkspaceObjectId? {
'''
)

# ------------------------------------------------------------------
# CONNECTION OVERLAY
# ------------------------------------------------------------------

overlay = ROOT / "app/src/main/java/com/smartnotes/documentworkspace/workspace/ConnectionOverlayView.kt"

exact_replace(
    overlay,
'''import com.smartnotes.core.model.SourceAnchor
import com.smartnotes.core.model.WorkspaceConnection
import com.smartnotes.core.model.WorkspaceObjectId
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt
''',
'''import com.smartnotes.core.model.WorkspaceConnection
import com.smartnotes.core.model.WorkspaceConnectionTarget
import com.smartnotes.core.model.WorkspaceObjectId
import kotlin.math.sqrt
'''
)

exact_replace(
    overlay,
'''        fun findConnectionStartAt(
            x: Float,
            y: Float
        ): WorkspaceObjectId?

        fun workspaceObjectPoint(
''',
'''        fun findConnectionStartAt(
            x: Float,
            y: Float
        ): WorkspaceObjectId?

        fun workspacePointFromOverlay(
            x: Float,
            y: Float
        ): PointF

        fun findWorkspaceObjectAt(
            x: Float,
            y: Float
        ): WorkspaceObjectId?

        fun workspaceObjectPoint(
'''
)

exact_replace(
    overlay,
'''        fun sourceAnchorPoint(
            anchor: SourceAnchor
        ): PointF?

        fun onConnectionGestureFinished(
''',
'''        fun connectionTargetPoint(
            target: WorkspaceConnectionTarget
        ): PointF?

        fun isPenActive(): Boolean

        fun onConnectionGestureFinished(
'''
)

exact_replace(
    overlay,
'''                    val end =
                        currentListener.sourceAnchorPoint(
                            connection.sourceAnchor
                        ) ?: return@forEach
''',
'''                    val end =
                        currentListener.connectionTargetPoint(
                            connection.target
                        ) ?: return@forEach
'''
)

exact_replace(
    overlay,
'''                val objectId =
                    currentListener.findConnectionStartAt(
                        event.x,
                        event.y
                    )

                if (objectId != null) {
''',
'''                val objectId =
                    if (currentListener.isPenActive()) {
                        val workspacePoint =
                            currentListener.workspacePointFromOverlay(
                                event.x,
                                event.y
                            )

                        currentListener.findWorkspaceObjectAt(
                            workspacePoint.x,
                            workspacePoint.y
                        )
                    } else {
                        currentListener.findConnectionStartAt(
                            event.x,
                            event.y
                        )
                    }

                if (objectId != null) {
'''
)

exact_replace(
    overlay,
'''            val end =
                currentListener.sourceAnchorPoint(
                    connection.sourceAnchor
                ) ?: return@forEach

            val distance =
                distanceToCubic(
''',
'''            val end =
                currentListener.connectionTargetPoint(
                    connection.target
                ) ?: return@forEach

            val distance =
                distanceToConnectionSegment(
'''
)

exact_replace(
    overlay,
'''    private fun distanceToCubic(
''',
'''    private fun distanceToConnectionSegment(
'''
)

# ------------------------------------------------------------------
# MAIN ACTIVITY
# ------------------------------------------------------------------

main = ROOT / "app/src/main/java/com/smartnotes/documentworkspace/MainActivity.kt"

exact_replace(
    main,
'''import com.smartnotes.core.model.WorkspaceConnection
import com.smartnotes.core.model.WorkspaceObjectId
''',
'''import com.smartnotes.core.model.WorkspaceConnection
import com.smartnotes.core.model.WorkspaceConnectionTarget
import com.smartnotes.core.model.WorkspaceObjectId
'''
)

exact_replace(
    main,
'''                override fun findConnectionStartAt(
                    x: Float,
                    y: Float
                ): WorkspaceObjectId? {
''',
'''                override fun workspacePointFromOverlay(
                    x: Float,
                    y: Float
                ): PointF {
                    return pointInView(
                        connectionOverlay,
                        workspaceView,
                        x,
                        y
                    )
                }

                override fun findWorkspaceObjectAt(
                    x: Float,
                    y: Float
                ): WorkspaceObjectId? {
                    return workspaceView.findWorkspaceObjectAt(
                        x,
                        y
                    )
                }

                override fun findConnectionStartAt(
                    x: Float,
                    y: Float
                ): WorkspaceObjectId? {
'''
)

exact_replace(
    main,
'''                override fun sourceAnchorPoint(
                    anchor: com.smartnotes.core.model.SourceAnchor
                ): PointF? {
                    val point =
                        documentViewport.sourceAnchorCenterInView(
                            anchor
                        ) ?: return null

                    return pointInView(
                        documentViewport,
                        connectionOverlay,
                        point.x,
                        point.y
                    )
                }

                override fun onConnectionGestureFinished(
''',
'''                override fun connectionTargetPoint(
                    target: WorkspaceConnectionTarget
                ): PointF? {
                    return when (target) {
                        is WorkspaceConnectionTarget.DocumentSource -> {
                            val point =
                                documentViewport.sourceAnchorCenterInView(
                                    target.sourceAnchor
                                ) ?: return null

                            pointInView(
                                documentViewport,
                                connectionOverlay,
                                point.x,
                                point.y
                            )
                        }

                        is WorkspaceConnectionTarget.WorkspaceObject -> {
                            val point =
                                workspaceView.connectionHandleCenterInView(
                                    target.objectId
                                ) ?: return null

                            pointInView(
                                workspaceView,
                                connectionOverlay,
                                point.x,
                                point.y
                            )
                        }
                    }
                }

                override fun isPenActive(): Boolean {
                    return workspaceView.getInkTool() == InkTool.PEN
                }

                override fun onConnectionGestureFinished(
'''
)

# Replace the entire existing connection creation method.
connection_method_pattern = re.compile(
r'''    private fun createConnectionFromGesture\(
        objectId: WorkspaceObjectId,
        overlayX: Float,
        overlayY: Float
    \) \{.*?
    \n    \}\n\n    private fun focusConnectionSource\(''',
re.DOTALL
)

connection_method_replacement = '''    private fun createConnectionFromGesture(
        objectId: WorkspaceObjectId,
        overlayX: Float,
        overlayY: Float
    ) {
        val projectId =
            currentProjectId ?: return

        val workspacePoint =
            pointInView(
                connectionOverlay,
                workspaceView,
                overlayX,
                overlayY
            )

        val workspaceTarget =
            workspaceView.findWorkspaceObjectAt(
                workspacePoint.x,
                workspacePoint.y
            )

        if (
            workspaceTarget != null &&
            workspaceTarget != objectId
        ) {
            val target =
                WorkspaceConnectionTarget.WorkspaceObject(
                    workspaceTarget
                )

            if (
                workspaceConnections.any {
                    it.fromObjectId == objectId &&
                        it.target == target
                }
            ) {
                statusText.text =
                    "These workspace objects are already connected."
                return
            }

            workspaceConnections +=
                WorkspaceConnection(
                    id = ConnectionId.new(),
                    projectId = projectId,
                    fromObjectId = objectId,
                    target = target,
                    type = ConnectionType.RELATED
                )

            connectionOverlay.setConnections(
                workspaceConnections
            )

            saveWorkspaceState()

            statusText.text =
                "Workspace connection created."
            return
        }

        val documentId =
            currentDocumentId ?: return

        val selection =
            currentSelection ?: run {
                statusText.text =
                    "Release on a workspace object or selected PDF passage."
                return
            }

        val documentPoint =
            pointInView(
                connectionOverlay,
                documentViewport,
                overlayX,
                overlayY
            )

        if (
            !documentViewport.isPointInsideCurrentSelection(
                documentPoint.x,
                documentPoint.y
            )
        ) {
            statusText.text =
                "Release on a workspace object or selected PDF passage."
            return
        }

        val pageText =
            pageTexts.getOrNull(
                selection.pageIndex
            ) ?: run {
                statusText.text =
                    "Selected PDF page is unavailable."
                return
            }

        val sourceAnchor =
            try {
                SourceAnchorFactory.create(
                    documentId,
                    pageText,
                    selection
                )
            } catch (error: Throwable) {
                android.util.Log.e(
                    "DocumentWorkspace",
                    "CONNECTION_ANCHOR_CREATE_FAILED",
                    error
                )

                statusText.text =
                    "The selected passage could not be anchored."
                return
            }

        val target =
            WorkspaceConnectionTarget.DocumentSource(
                documentId = documentId,
                sourceAnchor = sourceAnchor
            )

        if (
            workspaceConnections.any {
                it.fromObjectId == objectId &&
                    it.target == target
            }
        ) {
            statusText.text =
                "This passage is already connected."
            return
        }

        workspaceConnections +=
            WorkspaceConnection(
                id = ConnectionId.new(),
                projectId = projectId,
                fromObjectId = objectId,
                target = target,
                type = ConnectionType.RELATED
            )

        connectionOverlay.setConnections(
            workspaceConnections
        )

        saveWorkspaceState()

        statusText.text =
            "Connection created."
    }

    private fun focusConnectionSource('''

regex_replace(
    main,
    connection_method_pattern.pattern,
    connection_method_replacement,
    re.DOTALL
)

exact_replace(
    main,
'''                                fromObjectId =
                                    persisted.fromObjectId,
                                documentId =
                                    persisted.documentId,
                                sourceAnchor =
                                    persisted.sourceAnchor,
                                type =
                                    persisted.type
''',
'''                                fromObjectId =
                                    persisted.fromObjectId,
                                target =
                                    persisted.target,
                                type =
                                    persisted.type
'''
)

exact_replace(
    main,
'''                            fromObjectId = connection.fromObjectId,
                            documentId = connection.documentId,
                            sourceAnchor = connection.sourceAnchor,
                            type = connection.type
''',
'''                            fromObjectId = connection.fromObjectId,
                            target = connection.target,
                            type = connection.type
'''
)

print("M3 connection endpoint patch applied.")
print("Backups created with suffix: .m3-connection-backup")
