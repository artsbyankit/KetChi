package app.ketchi

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes

class SubtitleFile(val uri: Uri, val name: String) {
    val extension = name.substringAfterLast('.', "").lowercase()

    private val mimeType = when (extension) {
        "srt" -> MimeTypes.APPLICATION_SUBRIP
        "vtt" -> MimeTypes.TEXT_VTT
        "ass", "ssa" -> MimeTypes.TEXT_SSA
        else -> null
    }

    val isSupported get() = mimeType != null

    fun forPlayer(): MediaItem.SubtitleConfiguration =
        MediaItem.SubtitleConfiguration.Builder(uri)
            .setMimeType(mimeType)
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()
}

/** Where the folder picker should open: next to [movie], if we can tell where that is. */
fun folderOf(context: Context, movie: Uri): Uri? =
    folderId(context, movie)?.let { DocumentsContract.buildDocumentUri(STORAGE, it) }

/** Looks beside the movie, in the folders the viewer has let us read. */
fun findSubtitles(context: Context, movie: Uri, movieName: String): SubtitleFile? {
    val resolver = context.contentResolver
    val movieFolder = folderId(context, movie)
    val folders = resolver.persistedUriPermissions.map { it.uri }.filter(DocumentsContract::isTreeUri)
    return folders.firstNotNullOfOrNull { folder ->
        try {
            val files = listFiles(resolver, folder, folderInside(folder, movieFolder))
            val names = files.map { it.name }
            val match = if (movieName in names) Native.pickSubtitles(movieName, names.toTypedArray()) else -1
            files.getOrNull(match)
        } catch (_: Exception) {
            null // the folder was moved, deleted or is on a card that isn't there
        }
    }
}

private const val STORAGE = "com.android.externalstorage.documents"

/** "primary:Movies/Up/Up.mkv" is in "primary:Movies/Up", and "primary:Up.mkv" is in "primary:". */
private fun parentOf(documentId: String): String {
    val storage = documentId.substringBefore(':') + ":"
    return documentId.substringBeforeLast('/', storage)
}

private fun folderId(context: Context, movie: Uri): String? = try {
    when {
        movie.authority == STORAGE -> parentOf(DocumentsContract.getDocumentId(movie))
        // Movies picked from "Recent" or "Videos" only have a number, so ask where the file is.
        else -> MediaStore.getMediaUri(context, movie)?.let { media ->
            val columns = arrayOf(MediaStore.MediaColumns.VOLUME_NAME, MediaStore.MediaColumns.RELATIVE_PATH)
            context.contentResolver.query(media, columns, null, null, null)?.use { row ->
                val onPhone = row.moveToFirst() && row.getString(0) == MediaStore.VOLUME_EXTERNAL_PRIMARY
                if (onPhone) "primary:" + row.getString(1).trimEnd('/') else null
            }
        }
    }
} catch (_: Exception) {
    null // the viewer can still find the folder themselves
}

/** The movie's own folder if [folder] contains it, otherwise [folder] itself. */
private fun folderInside(folder: Uri, movieFolder: String?): String {
    val top = DocumentsContract.getTreeDocumentId(folder)
    if (movieFolder == null || folder.authority != STORAGE) return top
    val contained = movieFolder.startsWith("$top/") || (top.endsWith(":") && movieFolder.startsWith(top))
    return if (contained) movieFolder else top
}

private fun listFiles(resolver: ContentResolver, folder: Uri, documentId: String): List<SubtitleFile> {
    val columns = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
    )
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, documentId)
    return resolver.query(children, columns, null, null, null)?.use { rows ->
        buildList {
            while (rows.moveToNext()) {
                val uri = DocumentsContract.buildDocumentUriUsingTree(folder, rows.getString(0))
                add(SubtitleFile(uri, rows.getString(1)))
            }
        }
    }.orEmpty()
}
