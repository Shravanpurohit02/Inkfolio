package com.smartnotes.document.pdf

import android.util.AtomicFile
import com.smartnotes.core.model.CharacterGeometry
import com.smartnotes.core.model.PageText
import com.smartnotes.core.model.TextRect
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

/**
 * Persistent cache for extracted PDF page text and character geometry.
 *
 * Cache entries are scoped to a SHA-256 fingerprint of the complete PDF
 * contents. Every entry is versioned and validated before being returned.
 */
internal class PageTextCache(
    private val rootDirectory: File
) {
    companion object {
        private const val MAGIC = 0x534E5043 // SNPC
        private const val VERSION = 3

        private const val MAX_CACHE_FILE_BYTES = 128 * 1024 * 1024
        private const val MAX_TEXT_BYTES = 32 * 1024 * 1024
        private const val MAX_CHARACTERS = 8_000_000
    }

    fun read(
        fingerprint: String,
        pageIndex: Int
    ): PageText? {
        if (!isValidFingerprint(fingerprint) || pageIndex < 0) {
            return null
        }

        val file = pageFile(fingerprint, pageIndex)
        if (!file.isFile || file.length() !in 1..MAX_CACHE_FILE_BYTES.toLong()) {
            return null
        }

        return try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                if (input.readInt() != MAGIC) return null
                if (input.readInt() != VERSION) return null
                if (input.readUTF() != fingerprint) return null
                if (input.readInt() != pageIndex) return null

                val textLength = input.readInt()
                if (textLength !in 0..MAX_TEXT_BYTES) return null

                val textBytes = ByteArray(textLength)
                input.readFully(textBytes)
                val text = textBytes.toString(Charsets.UTF_8)

                // Reject malformed UTF-8 that was decoded using replacement chars.
                if (!text.toByteArray(Charsets.UTF_8).contentEquals(textBytes)) {
                    return null
                }

                val count = input.readInt()
                if (count !in 0..MAX_CHARACTERS || count != text.length) {
                    return null
                }

                val characters = ArrayList<CharacterGeometry>(count)

                repeat(count) { expectedIndex ->
                    val characterIndex = input.readInt()
                    val codePoint = input.readInt()

                    val left = input.readDouble()
                    val top = input.readDouble()
                    val right = input.readDouble()
                    val bottom = input.readDouble()

                    if (characterIndex != expectedIndex) return null
                    if (codePoint < 0 || codePoint > Character.MAX_CODE_POINT) {
                        return null
                    }

                    if (
                        !left.isFinite() ||
                        !top.isFinite() ||
                        !right.isFinite() ||
                        !bottom.isFinite() ||
                        left > right ||
                        top > bottom
                    ) {
                        return null
                    }

                    characters += CharacterGeometry(
                        characterIndex = characterIndex,
                        codePoint = codePoint,
                        rect = TextRect(
                            left = left,
                            top = top,
                            right = right,
                            bottom = bottom
                        )
                    )
                }

                // A valid entry must end exactly after the final character.
                if (input.read() != -1) return null

                PageText(
                    pageIndex = pageIndex,
                    text = text,
                    characters = characters
                )
            }
        } catch (_: Exception) {
            // A corrupt, truncated, or incompatible cache must never break opening.
            null
        }
    }

    fun write(
        fingerprint: String,
        pageText: PageText
    ) {
        if (!isValidFingerprint(fingerprint) || pageText.pageIndex < 0) {
            return
        }

        if (
            pageText.text.length != pageText.characters.size ||
            pageText.characters.size > MAX_CHARACTERS
        ) {
            return
        }

        if (pageText.characters.withIndex().any { (index, character) ->
                character.characterIndex != index ||
                    !character.rect.left.isFinite() ||
                    !character.rect.top.isFinite() ||
                    !character.rect.right.isFinite() ||
                    !character.rect.bottom.isFinite() ||
                    character.rect.left > character.rect.right ||
                    character.rect.top > character.rect.bottom
            }
        ) {
            return
        }

        try {
            val textBytes = pageText.text.toByteArray(Charsets.UTF_8)
            if (textBytes.size > MAX_TEXT_BYTES) return

            val buffer = ByteArrayOutputStream()

            DataOutputStream(buffer).use { output ->
                output.writeInt(MAGIC)
                output.writeInt(VERSION)
                output.writeUTF(fingerprint)
                output.writeInt(pageText.pageIndex)
                output.writeInt(textBytes.size)
                output.write(textBytes)
                output.writeInt(pageText.characters.size)

                pageText.characters.forEach { character ->
                    output.writeInt(character.characterIndex)
                    output.writeInt(character.codePoint)
                    output.writeDouble(character.rect.left)
                    output.writeDouble(character.rect.top)
                    output.writeDouble(character.rect.right)
                    output.writeDouble(character.rect.bottom)
                }
            }

            val bytes = buffer.toByteArray()
            if (bytes.size > MAX_CACHE_FILE_BYTES) return

            val destination = pageFile(fingerprint, pageText.pageIndex)
            val parent = destination.parentFile ?: return

            if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
                return
            }

            val atomicFile = AtomicFile(destination)
            var stream: java.io.FileOutputStream? = null

            try {
                stream = atomicFile.startWrite()
                stream.write(bytes)
                atomicFile.finishWrite(stream)
                stream = null
            } catch (error: Exception) {
                if (stream != null) {
                    atomicFile.failWrite(stream)
                }
                throw error
            }
        } catch (_: Exception) {
            // Persistence is best-effort; successful extraction remains usable.
        }
    }

    private fun pageFile(
        fingerprint: String,
        pageIndex: Int
    ): File {
        return File(
            File(rootDirectory, fingerprint),
            "page-$pageIndex.bin"
        )
    }

    private fun isValidFingerprint(value: String): Boolean {
        return value.length == 64 && value.all { character ->
            character in '0'..'9' || character in 'a'..'f'
        }
    }
}
