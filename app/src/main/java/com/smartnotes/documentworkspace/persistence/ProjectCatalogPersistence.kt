package com.smartnotes.documentworkspace.persistence

import android.content.Context
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

/**
 * Durable metadata catalog for projects and their source documents.
 *
 * Workspace content remains owned by WorkspacePersistence until the
 * versioned project-content migration is implemented.
 */
data class ProjectCatalogDocument(
    val documentId: String,
    val displayName: String,
    val sourceUri: String,
    val type: String,
    val lastOpenedAt: Long
)

data class ProjectCatalogProject(
    val id: String,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
    val documents: List<ProjectCatalogDocument>
)

class ProjectCatalogPersistence(context: Context) {

    companion object {
        private const val PREFS_NAME = "document_workspace_project_catalog"
        private const val CATALOG_KEY = "catalog_json"
        private const val SCHEMA_VERSION = 1

        private const val KEY_VERSION = "version"
        private const val KEY_PROJECTS = "projects"
        private const val KEY_ID = "id"
        private const val KEY_NAME = "name"
        private const val KEY_CREATED_AT = "createdAt"
        private const val KEY_UPDATED_AT = "updatedAt"
        private const val KEY_DOCUMENTS = "documents"
        private const val KEY_DOCUMENT_ID = "documentId"
        private const val KEY_DISPLAY_NAME = "displayName"
        private const val KEY_SOURCE_URI = "sourceUri"
        private const val KEY_TYPE = "type"
        private const val KEY_LAST_OPENED_AT = "lastOpenedAt"
    }

    private val preferences =
        context.applicationContext.getSharedPreferences(
            PREFS_NAME,
            Context.MODE_PRIVATE
        )

    /**
     * Lists catalog projects and their documents.
     *
     * An empty list means no catalog has been created yet.
     * Null means existing catalog data is malformed or unsupported;
     * callers must not treat that case as an empty catalog and overwrite it.
     */
    @Synchronized
    fun listProjects(): List<ProjectCatalogProject>? {
        val encoded = preferences.getString(CATALOG_KEY, null)
            ?: return emptyList()

        return try {
            val root = JSONObject(encoded)
            if (
                root.optInt(KEY_VERSION, -1) != SCHEMA_VERSION
            ) {
                return null
            }

            val projects = root.optJSONArray(KEY_PROJECTS)
                ?: return null

            buildList {
                for (projectIndex in 0 until projects.length()) {
                    val projectJson =
                        projects.optJSONObject(projectIndex)
                            ?: return null

                    val projectId =
                        projectJson.optString(KEY_ID).takeIf {
                            it.isNotBlank()
                        } ?: return null

                    val projectName =
                        projectJson.optString(KEY_NAME).takeIf {
                            it.isNotBlank()
                        } ?: return null

                    val createdAt =
                        projectJson.optLong(KEY_CREATED_AT, -1L)
                    val updatedAt =
                        projectJson.optLong(KEY_UPDATED_AT, -1L)

                    if (createdAt < 0L || updatedAt < 0L) {
                        return null
                    }

                    val documentsJson =
                        projectJson.optJSONArray(KEY_DOCUMENTS)
                            ?: return null

                    val documents = buildList {
                        for (
                            documentIndex in
                                0 until documentsJson.length()
                        ) {
                            val documentJson =
                                documentsJson.optJSONObject(
                                    documentIndex
                                ) ?: return null

                            val documentId =
                                documentJson.optString(
                                    KEY_DOCUMENT_ID
                                ).takeIf {
                                    it.isNotBlank()
                                } ?: return null

                            val displayName =
                                documentJson.optString(
                                    KEY_DISPLAY_NAME
                                ).takeIf {
                                    it.isNotBlank()
                                } ?: return null

                            val sourceUri =
                                documentJson.optString(
                                    KEY_SOURCE_URI
                                ).takeIf {
                                    it.isNotBlank()
                                } ?: return null

                            val type =
                                documentJson.optString(
                                    KEY_TYPE
                                ).takeIf {
                                    it.isNotBlank()
                                } ?: return null

                            val lastOpenedAt =
                                documentJson.optLong(
                                    KEY_LAST_OPENED_AT,
                                    -1L
                                )

                            if (lastOpenedAt < 0L) {
                                return null
                            }

                            add(
                                ProjectCatalogDocument(
                                    documentId = documentId,
                                    displayName = displayName,
                                    sourceUri = sourceUri,
                                    type = type,
                                    lastOpenedAt = lastOpenedAt
                                )
                            )
                        }
                    }

                    add(
                        ProjectCatalogProject(
                            id = projectId,
                            name = projectName,
                            createdAt = createdAt,
                            updatedAt = updatedAt,
                            documents = documents
                        )
                    )
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Creates a new, initially empty project.
     *
     * Returns null for invalid names, corrupt/unsupported existing
     * catalog data, or a failed durable write.
     */
    @Synchronized
    fun createProject(name: String): ProjectCatalogProject? {
        val cleanName = name.trim()
        if (cleanName.isBlank()) return null

        val existing = preferences.getString(CATALOG_KEY, null)

        val root = if (existing == null) {
            JSONObject()
                .put(KEY_VERSION, SCHEMA_VERSION)
                .put(KEY_PROJECTS, JSONArray())
        } else {
            try {
                JSONObject(existing).also { decoded ->
                    if (
                        decoded.optInt(KEY_VERSION, -1) !=
                            SCHEMA_VERSION ||
                        decoded.optJSONArray(KEY_PROJECTS) == null
                    ) {
                        return null
                    }
                }
            } catch (_: Exception) {
                return null
            }
        }

        val projects = root.optJSONArray(KEY_PROJECTS)
            ?: return null

        // Validate existing entries before modifying the catalog.
        for (index in 0 until projects.length()) {
            val existingProject =
                projects.optJSONObject(index) ?: return null

            if (
                existingProject.optString(KEY_ID).isBlank() ||
                existingProject.optJSONArray(KEY_DOCUMENTS) == null
            ) {
                return null
            }
        }

        val now = System.currentTimeMillis()
        val project = ProjectCatalogProject(
            id = UUID.randomUUID().toString(),
            name = cleanName,
            createdAt = now,
            updatedAt = now,
            documents = emptyList()
        )

        projects.put(
            JSONObject()
                .put(KEY_ID, project.id)
                .put(KEY_NAME, project.name)
                .put(KEY_CREATED_AT, project.createdAt)
                .put(KEY_UPDATED_AT, project.updatedAt)
                .put(KEY_DOCUMENTS, JSONArray())
        )

        val committed = preferences.edit()
            .putString(CATALOG_KEY, root.toString())
            .commit()

        return if (committed) project else null
    }

    /**
     * Atomically creates a project and registers all of its imported documents.
     *
     * A single SharedPreferences commit prevents a partially imported project
     * from appearing in the library when one document cannot be registered.
     * Existing catalog data is never replaced when it is malformed or has an
     * unsupported schema version.
     */
    @Synchronized
    fun createProjectWithDocuments(
        name: String,
        documents: List<ProjectCatalogDocument>
    ): ProjectCatalogProject? {
        val cleanName = name.trim()
        if (cleanName.isBlank()) return null

        val seenDocumentIds = HashSet<String>()
        for (document in documents) {
            if (
                document.documentId.isBlank() ||
                document.displayName.isBlank() ||
                document.sourceUri.isBlank() ||
                document.type.isBlank() ||
                !seenDocumentIds.add(document.documentId)
            ) {
                return null
            }
        }

        val existing = preferences.getString(CATALOG_KEY, null)
        if (existing != null && listProjects() == null) {
            return null
        }

        val root = if (existing == null) {
            JSONObject()
                .put(KEY_VERSION, SCHEMA_VERSION)
                .put(KEY_PROJECTS, JSONArray())
        } else {
            try {
                JSONObject(existing).also { decoded ->
                    if (
                        decoded.optInt(KEY_VERSION, -1) != SCHEMA_VERSION ||
                        decoded.optJSONArray(KEY_PROJECTS) == null
                    ) {
                        return null
                    }
                }
            } catch (_: Exception) {
                return null
            }
        }

        val projects = root.optJSONArray(KEY_PROJECTS) ?: return null
        val now = System.currentTimeMillis()
        val persistedDocuments = documents.map { document ->
            document.copy(lastOpenedAt = now)
        }
        val documentsJson = JSONArray()
        persistedDocuments.forEach { document ->
            documentsJson.put(
                JSONObject()
                    .put(KEY_DOCUMENT_ID, document.documentId)
                    .put(KEY_DISPLAY_NAME, document.displayName)
                    .put(KEY_SOURCE_URI, document.sourceUri)
                    .put(KEY_TYPE, document.type)
                    .put(KEY_LAST_OPENED_AT, document.lastOpenedAt)
            )
        }

        val project = ProjectCatalogProject(
            id = UUID.randomUUID().toString(),
            name = cleanName,
            createdAt = now,
            updatedAt = now,
            documents = persistedDocuments
        )
        projects.put(
            JSONObject()
                .put(KEY_ID, project.id)
                .put(KEY_NAME, project.name)
                .put(KEY_CREATED_AT, project.createdAt)
                .put(KEY_UPDATED_AT, project.updatedAt)
                .put(KEY_DOCUMENTS, documentsJson)
        )

        val committed = preferences.edit()
            .putString(CATALOG_KEY, root.toString())
            .commit()
        return if (committed) project else null
    }

    /**
     * Registers or updates a document without deleting other projects
     * or documents. Returns false if existing catalog data is invalid
     * or if Android cannot commit the updated catalog.
     */
    @Synchronized
    fun upsertDocument(
        projectId: String,
        documentId: String,
        sourceUri: String,
        displayName: String
    ): Boolean {
        if (
            projectId.isBlank() ||
            documentId.isBlank() ||
            sourceUri.isBlank() ||
            displayName.isBlank()
        ) {
            return false
        }

        val existing =
            preferences.getString(CATALOG_KEY, null)

        val root = if (existing == null) {
            JSONObject()
                .put(KEY_VERSION, SCHEMA_VERSION)
                .put(KEY_PROJECTS, JSONArray())
        } else {
            try {
                JSONObject(existing).also { decoded ->
                    if (
                        decoded.optInt(KEY_VERSION, -1) !=
                        SCHEMA_VERSION ||
                        decoded.optJSONArray(KEY_PROJECTS) == null
                    ) {
                        return false
                    }
                }
            } catch (_: JSONException) {
                // Never replace an unreadable catalog with an empty one.
                return false
            }
        }

        val projects =
            root.optJSONArray(KEY_PROJECTS) ?: return false

        val now = System.currentTimeMillis()
        var project: JSONObject? = null

        for (index in 0 until projects.length()) {
            val candidate =
                projects.optJSONObject(index) ?: return false

            if (candidate.optString(KEY_ID) == projectId) {
                project = candidate
                break
            }
        }

        if (project == null) {
            val projectName =
                displayName.substringBeforeLast('.', displayName)
                    .trim()
                    .ifBlank { displayName }

            project = JSONObject()
                .put(KEY_ID, projectId)
                .put(KEY_NAME, projectName)
                .put(KEY_CREATED_AT, now)
                .put(KEY_UPDATED_AT, now)
                .put(KEY_DOCUMENTS, JSONArray())

            projects.put(project)
        }

        val resolvedProject =
            project ?: return false

        val documents =
            resolvedProject.optJSONArray(KEY_DOCUMENTS) ?: return false

        var documentFound = false

        for (index in 0 until documents.length()) {
            val document =
                documents.optJSONObject(index) ?: return false

            if (document.optString(KEY_DOCUMENT_ID) == documentId) {
                document.put(KEY_DISPLAY_NAME, displayName)
                document.put(KEY_SOURCE_URI, sourceUri)
                document.put(KEY_TYPE, "PDF")
                document.put(KEY_LAST_OPENED_AT, now)
                documentFound = true
                break
            }
        }

        if (!documentFound) {
            documents.put(
                JSONObject()
                    .put(KEY_DOCUMENT_ID, documentId)
                    .put(KEY_DISPLAY_NAME, displayName)
                    .put(KEY_SOURCE_URI, sourceUri)
                    .put(KEY_TYPE, "PDF")
                    .put(KEY_LAST_OPENED_AT, now)
            )
        }

        resolvedProject.put(KEY_UPDATED_AT, now)

        return preferences.edit()
            .putString(CATALOG_KEY, root.toString())
            .commit()
    }

    /**
     * Renames an existing project without changing its ID or document links.
     * Returns false if the catalog is invalid, the project does not exist,
     * the name is blank, or the durable write fails.
     */
    @Synchronized
    fun renameProject(projectId: String, newName: String): Boolean {
        val cleanName = newName.trim()
        if (projectId.isBlank() || cleanName.isBlank()) return false

        val encoded = preferences.getString(CATALOG_KEY, null) ?: return false

        val root = try {
            JSONObject(encoded)
        } catch (_: Exception) {
            return false
        }

        if (
            root.optInt(KEY_VERSION, -1) != SCHEMA_VERSION ||
            root.optJSONArray(KEY_PROJECTS) == null
        ) {
            return false
        }

        val projects = root.optJSONArray(KEY_PROJECTS) ?: return false
        var target: JSONObject? = null

        for (index in 0 until projects.length()) {
            val candidate = projects.optJSONObject(index) ?: return false
            if (
                candidate.optString(KEY_ID).isBlank() ||
                candidate.optJSONArray(KEY_DOCUMENTS) == null
            ) {
                return false
            }
            if (candidate.optString(KEY_ID) == projectId) {
                target = candidate
            }
        }

        val project = target ?: return false
        project.put(KEY_NAME, cleanName)
        project.put(KEY_UPDATED_AT, System.currentTimeMillis())

        return preferences.edit()
            .putString(CATALOG_KEY, root.toString())
            .commit()
    }

    /**
     * Removes a document entry from a project's catalog without deleting
     * the underlying PDF file from device storage.
     *
     * Returns false if the catalog is invalid, the project/document does
     * not exist, or the durable write fails.
     */
    @Synchronized
    fun removeDocument(projectId: String, documentId: String): Boolean {
        if (projectId.isBlank() || documentId.isBlank()) return false

        val encoded = preferences.getString(CATALOG_KEY, null) ?: return false

        val root = try {
            JSONObject(encoded)
        } catch (_: Exception) {
            return false
        }

        if (
            root.optInt(KEY_VERSION, -1) != SCHEMA_VERSION ||
            root.optJSONArray(KEY_PROJECTS) == null
        ) {
            return false
        }

        val projects = root.optJSONArray(KEY_PROJECTS) ?: return false

        for (index in 0 until projects.length()) {
            val project = projects.optJSONObject(index) ?: return false
            if (project.optString(KEY_ID) != projectId) continue

            val documents = project.optJSONArray(KEY_DOCUMENTS) ?: return false
            var removed = false

            for (docIndex in 0 until documents.length()) {
                val document = documents.optJSONObject(docIndex)
                if (document?.optString(KEY_DOCUMENT_ID) == documentId) {
                    documents.remove(docIndex)
                    removed = true
                    break
                }
            }

            if (!removed) return false

            project.put(KEY_UPDATED_AT, System.currentTimeMillis())

            return preferences.edit()
                .putString(CATALOG_KEY, root.toString())
                .commit()
        }

        return false
    }

    /**
     * Returns the raw catalog JSON for diagnostics and future project
     * library UI. Returns null when no catalog exists or its contents
     * cannot be trusted.
     */
    /**
     * Exports every key/value pair in this persistence store as strings,
     * suitable for bundling into a .dw backup archive.
     */
    @Synchronized
    fun exportEntries(): Map<String, String> {
        return preferences.all.entries.associate {
            it.key to (it.value?.toString() ?: "")
        }
    }

    /**
     * Replaces every entry in this persistence store with the given entries.
     * Returns false if the durable write fails.
     */
    @Synchronized
    fun importEntries(entries: Map<String, String>): Boolean {
        return preferences.edit().apply {
            clear()
            entries.forEach { (key, value) -> putString(key, value) }
        }.commit()
    }

    @Synchronized
    fun readCatalogJson(): String? {
        val encoded =
            preferences.getString(CATALOG_KEY, null) ?: return null

        return try {
            val root = JSONObject(encoded)
            if (
                root.optInt(KEY_VERSION, -1) != SCHEMA_VERSION ||
                root.optJSONArray(KEY_PROJECTS) == null
            ) {
                null
            } else {
                root.toString()
            }
        } catch (_: JSONException) {
            null
        }
    }
}
