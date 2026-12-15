package com.ahmedx360.rhythmgame

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

internal data class DriveSyncSummary(
    val downloadedFiles: Int,
    val unchangedFiles: Int,
    val chartCount: Int,
    val playlistFound: Boolean
)

/**
 * Copies the selected Drive document tree into app-private storage.
 *
 * The selected tree URI is granted by Android's Storage Access Framework.
 * No Google Drive API key, OAuth client secret, or public link is stored here.
 */
internal object DriveLibraryCache {
    const val SOURCE_PREFERENCES = "rhythmgame_android"
    const val LIBRARY_URI_KEY = "library_tree_uri"
    private const val SYNC_PREFERENCES = "rhythmgame_drive_cache"
    private const val CACHE_FOLDER = "drive_library"
    private const val PLAYLIST_NAME = "youtube_videos.txt"

    fun directory(context: Context): File =
        File(context.filesDir, CACHE_FOLDER).apply { mkdirs() }

    fun cachedFile(context: Context, name: String): File? {
        if (!isSafeFileName(name)) return null
        return File(directory(context), name).takeIf { it.isFile && it.canRead() }
    }

    fun cachedChartCount(context: Context): Int =
        directory(context).listFiles().orEmpty().count {
            it.isFile && it.name.endsWith(".json", ignoreCase = true)
        }

    fun sync(
        context: Context,
        treeUri: Uri,
        force: Boolean = false
    ): DriveSyncSummary {
        val folder = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw SecurityException("The saved Drive folder permission is no longer valid.")
        if (!folder.isDirectory || !folder.canRead()) {
            throw SecurityException("The selected Drive folder cannot be read. Reconnect it in Collection.")
        }

        val remoteFiles = folder.listFiles().filter { document ->
            val name = document.name ?: return@filter false
            document.isFile && (
                name.equals(PLAYLIST_NAME, ignoreCase = true) ||
                    name.endsWith(".json", ignoreCase = true)
                ) && isSafeFileName(name)
        }

        val cache = directory(context)
        val metadata = context.getSharedPreferences(SYNC_PREFERENCES, Context.MODE_PRIVATE)
        val editor = metadata.edit()
        var downloaded = 0
        var unchanged = 0

        for (document in remoteFiles) {
            val name = document.name ?: continue
            val destination = File(cache, name)
            val size = document.length()
            val modified = document.lastModified()
            val signature = "$size:$modified"
            val previous = metadata.getString("source:$name", null)
            val metadataUnknown = size < 0L || modified <= 0L
            val needsCopy = force || !destination.isFile || metadataUnknown ||
                previous != signature || (size >= 0L && destination.length() != size)

            if (needsCopy) {
                copyDocument(context, document, destination, size)
                editor.putString("source:$name", signature)
                downloaded++
            } else {
                unchanged++
            }
        }
        editor.putLong("last_successful_sync", System.currentTimeMillis()).apply()

        return DriveSyncSummary(
            downloadedFiles = downloaded,
            unchangedFiles = unchanged,
            chartCount = cachedChartCount(context),
            playlistFound = remoteFiles.any { it.name.equals(PLAYLIST_NAME, true) }
        )
    }

    private fun copyDocument(
        context: Context,
        source: DocumentFile,
        destination: File,
        expectedSize: Long
    ) {
        val temporary = File(destination.parentFile, destination.name + ".download")
        temporary.delete()
        try {
            val input = context.contentResolver.openInputStream(source.uri)
                ?: throw IOException("Could not open ${source.name} from Google Drive.")
            input.use { sourceStream ->
                FileOutputStream(temporary).buffered().use { target ->
                    sourceStream.buffered().copyTo(target)
                }
            }
            if (expectedSize >= 0L && temporary.length() != expectedSize) {
                throw IOException(
                    "Downloaded ${source.name} has an unexpected size; the local copy was not replaced."
                )
            }

            if (destination.exists() && !destination.delete()) {
                throw IOException("Could not replace the cached file ${destination.name}.")
            }
            if (!temporary.renameTo(destination)) {
                throw IOException("Could not save ${destination.name} to local storage.")
            }
        } finally {
            temporary.delete()
        }
    }

    private fun isSafeFileName(name: String): Boolean =
        name.isNotBlank() &&
            name != "." &&
            name != ".." &&
            '/' !in name &&
            '\\' !in name &&
            name.length <= 240
}
