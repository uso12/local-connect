package com.localconnect.speedtest.model

import android.content.Context
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * Persistent, file-based store for the local user's profile media (photos & videos).
 *
 * Media used to be base64-inlined into the profile JSON, which OOM'd on large videos and forced
 * heavy compression. Now the full-resolution bytes live as files under filesDir and the profile
 * JSON only carries a small descriptor (id/mime/size/sha256 + a tiny inline thumbnail). Files are
 * streamed to a peer via the chat FILE_CHUNK protocol instead of being base64'd.
 */
object ProfileMediaStore {
    private const val DIR = "profile-media"

    fun dir(context: Context): File = File(context.filesDir, DIR).apply { mkdirs() }

    fun file(context: Context, mediaId: String): File = File(dir(context), mediaId)

    fun newId(): String = UUID.randomUUID().toString().replace("-", "")

    /** Persist raw bytes, returns the generated mediaId. */
    fun saveBytes(context: Context, bytes: ByteArray): String {
        val id = newId()
        file(context, id).writeBytes(bytes)
        return id
    }

    /** Persist from a stream (no full-file in memory), returns the generated mediaId. */
    fun saveStream(context: Context, input: InputStream): String {
        val id = newId()
        file(context, id).outputStream().use { input.copyTo(it) }
        return id
    }

    /** Move/copy an existing temp file into the store, returns the generated mediaId. */
    fun saveFile(context: Context, source: File): String {
        val id = newId()
        val dest = file(context, id)
        if (!source.renameTo(dest)) {
            source.inputStream().use { input -> dest.outputStream().use { input.copyTo(it) } }
        }
        return id
    }

    fun exists(context: Context, mediaId: String): Boolean =
        mediaId.isNotBlank() && file(context, mediaId).let { it.exists() && it.length() > 0 }

    fun sizeOf(context: Context, mediaId: String): Long =
        if (mediaId.isBlank()) 0L else file(context, mediaId).length()

    fun delete(context: Context, mediaId: String) {
        if (mediaId.isNotBlank()) runCatching { file(context, mediaId).delete() }
    }

    /** Delete any stored media files not referenced by [keepIds] (orphan sweep after a save). */
    fun gc(context: Context, keepIds: Set<String>) {
        runCatching {
            dir(context).listFiles()?.forEach { f ->
                if (f.name !in keepIds) f.delete()
            }
        }
    }

    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
