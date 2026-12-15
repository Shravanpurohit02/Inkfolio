package com.smartnotes.documentworkspace.importer

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Safely reads a LiquidText .ltproj archive and extracts its embedded PDFs.
 * The original archive and the original LiquidText IDs are retained. Annotation
 * payloads are not silently converted here: their surface and coordinate semantics
 * must be resolved before applying them to DocumentWorkspace's model.
 */
class LtprojArchiveImporter(private val context: Context) {
    private companion object {
        const val MAX_ARCHIVE_BYTES = 1_073_741_824L // 1 GiB
        const val MAX_MANIFEST_BYTES = 32L * 1024L * 1024L
        const val MAX_PDF_BYTES = 512L * 1024L * 1024L
        const val MAX_TOTAL_PDF_BYTES = 1_610_612_736L // 1.5 GiB
        const val MAX_ARCHIVE_ENTRIES = 100_000
    }
    data class ImportedDocument(
        val liquidTextId: String,
        val fileId: String,
        val title: String,
        val extractedPdf: File,
        val sourceBlobPath: String
    )

    data class ImportedProject(
        val importId: String,
        val originalArchive: File,
        val title: String,
        val documents: List<ImportedDocument>,
        val unavailableDocumentTitles: List<String>,
        val highlightCount: Int,
        val inkSurfaceCount: Int,
        val inkLinkCount: Int,
        val linkEndpointCount: Int,
        val workspacePageCount: Int,
        val inkSubArchiveCount: Int,
        val annotationManifest: File,
        val decodedStrokeCount: Int,
        val decodedPointCount: Int,
        val unresolvedInkArchiveCount: Int
    )

    fun importFromUri(resolver: ContentResolver, uri: Uri, displayName: String): ImportedProject {
        require(displayName.substringAfterLast('.', "").equals("ltproj", ignoreCase = true)) {
            "Selected file is not a .ltproj archive."
        }
        val importId = UUID.randomUUID().toString()
        val root = File(context.filesDir, "imported_ltproj/$importId")
        if (!root.mkdirs() && !root.isDirectory) throw IOException("Unable to create import directory.")
        val archive = File(root, "original.ltproj")
        try {
            resolver.openInputStream(uri)?.use { input ->
                FileOutputStream(archive).use { output ->
                    copyLimited(input, output, MAX_ARCHIVE_BYTES, "LiquidText archive")
                }
            } ?: throw IOException("Unable to read the selected project file.")

            ZipFile(archive).use { zip ->
                val entries = zip.entries().asSequence().toList()
                if (entries.size > MAX_ARCHIVE_ENTRIES) {
                    throw IOException("The project contains too many archive entries (${entries.size}).")
                }
                val normalizedNames = HashSet<String>(entries.size)
                entries.forEach { entry ->
                    val normalized = entry.name.replace('\\', '/').lowercase(Locale.ROOT)
                    if (normalized.startsWith("/") || normalized.split('/').any { it == ".." }) {
                        throw IOException("Unsafe path in LiquidText archive: ${entry.name}")
                    }
                    if (!normalizedNames.add(normalized)) {
                        throw IOException("Duplicate archive entry name: ${entry.name}")
                    }
                }
                val entitiesEntry = zip.getEntry("Entities.json")
                    ?: throw IOException("This .ltproj archive has no Entities.json manifest.")
                val entitiesBytes = readEntryLimited(zip, entitiesEntry, MAX_MANIFEST_BYTES, "Entities.json")
                val entities = try {
                    JSONObject(entitiesBytes.toString(Charsets.UTF_8))
                } catch (error: Exception) {
                    throw IOException("Entities.json is not valid JSON.", error)
                }
                val blobEntries = entries.asSequence()
                    .filter { !it.isDirectory && it.name.startsWith("Blobs/", ignoreCase = true) }
                    .associateBy { it.name.lowercase(Locale.ROOT) }

                val docs = entities.optJSONArray("Documents")
                    ?: throw IOException("The project manifest contains no Documents collection.")
                val outputDir = File(root, "documents")
                if (!outputDir.mkdirs() && !outputDir.isDirectory) throw IOException("Unable to create document directory.")
                val imported = ArrayList<ImportedDocument>()
                val unavailable = ArrayList<String>()
                var totalPdfBytes = 0L

                for (index in 0 until docs.length()) {
                    val record = docs.optJSONObject(index) ?: continue
                    val title = record.optString("Title", "Untitled document")
                    val id = record.optString("Id", "").takeIf { it.isNotBlank() }
                    val fileId = record.optString("FileID", "").takeIf { it.isNotBlank() }
                    if (id == null || fileId == null || record.isNull("FileContent")) {
                        unavailable += title
                        continue
                    }
                    val prefix = "blobs/filez${id.lowercase()}z${fileId.lowercase()}"
                    val blobEntry = blobEntries[prefix]
                        ?: blobEntries.entries.firstOrNull { it.key.startsWith(prefix) }?.value
                    if (blobEntry == null) {
                        unavailable += title
                        continue
                    }
                    if (blobEntry.size > MAX_PDF_BYTES) {
                        throw IOException("Embedded PDF '$title' exceeds the per-document size limit.")
                    }
                    val outputName = "${index + 1}_${safeFileName(title)}"
                    val pdf = File(outputDir, if (outputName.endsWith(".pdf", true)) outputName else "$outputName.pdf")
                    val copiedBytes = zip.getInputStream(blobEntry).use { input ->
                        FileOutputStream(pdf).use { output ->
                            copyLimited(input, output, MAX_PDF_BYTES, "Embedded PDF '$title'")
                        }
                    }
                    totalPdfBytes += copiedBytes
                    if (totalPdfBytes > MAX_TOTAL_PDF_BYTES) {
                        pdf.delete()
                        throw IOException("Embedded PDFs exceed the total extraction size limit.")
                    }
                    if (!hasPdfHeader(pdf)) {
                        pdf.delete()
                        unavailable += title
                        continue
                    }
                    imported += ImportedDocument(id, fileId, title, pdf, blobEntry.name)
                }

                if (imported.isEmpty()) throw IOException("No embedded PDF documents could be extracted from this project.")
                val annotations = LtprojAnnotationDecoder.decode(zip, entities, blobEntries)
                val annotationManifest = File(root, "annotation-import.json")
                annotationManifest.writeText(annotations.manifest.toString(2), Charsets.UTF_8)

                val desktop = entities.optJSONArray("Desktops")?.optJSONObject(0)
                val title = desktop?.optString("Title")?.takeIf { !it.isNullOrBlank() }
                    ?: displayName.substringBeforeLast('.', displayName)
                return ImportedProject(
                    importId = importId,
                    originalArchive = archive,
                    title = title,
                    documents = imported,
                    unavailableDocumentTitles = unavailable,
                    highlightCount = entities.optJSONArray("Highlights")?.length() ?: 0,
                    inkSurfaceCount = entities.optJSONArray("InkSurfaces")?.length() ?: 0,
                    inkLinkCount = entities.optJSONArray("InkLinks")?.length() ?: 0,
                    linkEndpointCount = entities.optJSONArray("LinkEndpoints")?.length() ?: 0,
                    workspacePageCount = entities.optJSONArray("WorkspacePages")?.length() ?: 0,
                    inkSubArchiveCount = entities.optJSONArray("InkSubArchives")?.length() ?: 0,
                    annotationManifest = annotationManifest,
                    decodedStrokeCount = annotations.decodedStrokeCount,
                    decodedPointCount = annotations.decodedPointCount,
                    unresolvedInkArchiveCount = annotations.unresolvedInkArchiveCount
                )
            }
        } catch (error: Exception) {
            root.deleteRecursively()
            throw error
        }
    }

    private fun copyLimited(input: InputStream, output: java.io.OutputStream, limit: Long, description: String): Long {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (total > limit - read) throw IOException("$description exceeds the size limit of $limit bytes.")
            output.write(buffer, 0, read)
            total += read
        }
        return total
    }

    private fun readEntryLimited(zip: ZipFile, entry: ZipEntry, limit: Long, description: String): ByteArray {
        if (entry.size > limit) throw IOException("$description exceeds the size limit of $limit bytes.")
        return zip.getInputStream(entry).use { input ->
            val output = java.io.ByteArrayOutputStream()
            copyLimited(input, output, limit, description)
            output.toByteArray()
        }
    }

    private fun hasPdfHeader(file: File): Boolean = file.inputStream().use { input ->
        val header = ByteArray(5)
        input.read(header) == 5 && header.contentEquals("%PDF-".toByteArray(Charsets.US_ASCII))
    }

    private fun safeFileName(value: String): String {
        val cleaned = value.replace(Regex("[^A-Za-z0-9._ -]"), "_")
            .trim().trim('.', ' ')
        return (cleaned.ifBlank { "document" }).take(100)
    }
}
