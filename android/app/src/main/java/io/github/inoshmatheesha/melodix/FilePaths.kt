package io.github.inoshmatheesha.melodix

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File

/**
 * The backend reads local music by file path, as on the desktop. These turn
 * the system pickers' document URIs back into paths, and fall back to a copy
 * inside the app when a file has no usable path.
 */
object FilePaths {
    private const val EXTERNAL = "com.android.externalstorage.documents"
    private const val MEDIA = "com.android.providers.media.documents"
    private const val DOWNLOADS = "com.android.providers.downloads.documents"

    @Suppress("DEPRECATION")
    private fun volumeRoot(volume: String): File =
        if (volume.equals("primary", ignoreCase = true)) Environment.getExternalStorageDirectory()
        else File("/storage/$volume")

    /** "primary:Music/Pop" style document id to a path. */
    private fun storagePath(docId: String): String? {
        val parts = docId.split(':', limit = 2)
        if (parts.size != 2) return null
        return File(volumeRoot(parts[0]), parts[1]).path
    }

    /** A folder picked with ACTION_OPEN_DOCUMENT_TREE. */
    fun treeToPath(tree: Uri): String? {
        if (tree.authority != EXTERNAL) return null
        return storagePath(DocumentsContract.getTreeDocumentId(tree))
    }

    @Suppress("DEPRECATION")
    private fun mediaDataPath(ctx: Context, uri: Uri): String? = try {
        ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (e: Exception) { null }

    /** A file picked with ACTION_OPEN_DOCUMENT, if it has a readable path. */
    fun documentToPath(ctx: Context, uri: Uri): String? {
        val path: String? = when {
            uri.scheme == "file" -> uri.path
            DocumentsContract.isDocumentUri(ctx, uri) -> {
                val id = DocumentsContract.getDocumentId(uri)
                when (uri.authority) {
                    EXTERNAL -> storagePath(id)
                    MEDIA -> {
                        val (type, num) = id.split(':', limit = 2).let { it[0] to it.getOrNull(1) }
                        val base = when (type) {
                            "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                            "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                            "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                            else -> MediaStore.Files.getContentUri("external")
                        }
                        num?.toLongOrNull()?.let { mediaDataPath(ctx, ContentUris.withAppendedId(base, it)) }
                    }
                    DOWNLOADS -> when {
                        id.startsWith("raw:") -> id.removePrefix("raw:")
                        id.startsWith("msf:") -> id.removePrefix("msf:").toLongOrNull()?.let {
                            mediaDataPath(ctx, ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), it))
                        }
                        else -> null
                    }
                    else -> null
                }
            }
            uri.scheme == "content" && uri.authority == MediaStore.AUTHORITY -> mediaDataPath(ctx, uri)
            else -> null
        }
        return path?.takeIf { File(it).canRead() }
    }

    fun displayName(ctx: Context, uri: Uri): String = try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (e: Exception) { null } ?: (uri.lastPathSegment?.substringAfterLast('/') ?: "file")

    /** Copies [uri] into [dir] under its own name (made unique). */
    fun copyInto(ctx: Context, uri: Uri, dir: File): String? {
        dir.mkdirs()
        val name = displayName(ctx, uri).replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "file" }
        var target = File(dir, name)
        var n = 1
        val stem = name.substringBeforeLast('.'); val ext = name.substringAfterLast('.', "")
        while (target.exists()) target = File(dir, "$stem ($n)" + if (ext.isNotEmpty()) ".$ext" else "").also { n++ }
        return try {
            ctx.contentResolver.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it) } }
            target.path
        } catch (e: Exception) { target.delete(); null }
    }

    /** A path for a picked song: its own, or a copy in the app's library. */
    fun audioPath(ctx: Context, uri: Uri): String? =
        documentToPath(ctx, uri) ?: copyInto(ctx, uri, File(MelodixRuntime.dataDir, "imported"))
}
