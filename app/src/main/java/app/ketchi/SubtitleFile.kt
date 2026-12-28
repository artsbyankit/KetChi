package app.ketchi

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

/** How the player knows subtitles that aren't inside the movie. */
const val OUR_SUBTITLES = "ketchi-own"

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
            .setId(OUR_SUBTITLES)
            .setLabel(name.substringAfterLast('/'))
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()
}

/**
 * Keeps our own copy, as some file apps only lend a file for a moment. Older subtitles are often not in
 * UTF-8, which would turn letters such as é into rubbish. Call it from a background thread.
 */
@Throws(IOException::class) // when there's no room for the copy
fun copySubtitles(context: Context, from: Uri, name: String): SubtitleFile? {
    val clean = name.removeSuffix(".txt").replace('/', ' ') // chat apps add ".txt"
    val folder = File(context.filesDir, "subtitles")
    val copy = SubtitleFile(Uri.fromFile(File(folder, clean)), clean)
    if (!copy.isSupported) return null
    val content = try {
        context.contentResolver.openInputStream(from)?.use(::readSome)
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
    if (content == null || content.isEmpty() || content.size > MOST_BYTES) return null

    // The old ones go only once the new ones are safe.
    folder.mkdirs()
    val new = File(folder, "new")
    new.writeText(decode(content))
    folder.listFiles()?.filter { it != new }?.forEach(File::delete)
    if (!new.renameTo(File(folder, clean))) throw IOException("couldn't keep the subtitles")
    return copy
}

private const val MOST_BYTES = 1024 * 1024 // what the partner's phone accepts

/** The words of a subtitle file, whatever its letters are kept in. Null if it can't be read. */
fun readSubtitles(context: Context, from: Uri): String? = try {
    context.contentResolver.openInputStream(from)?.use(::readSome)?.takeIf { it.size <= MOST_BYTES }?.let(::decode)
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}

/** All of a small file, and just enough of a big one to see that it is too big. */
private fun readSome(from: InputStream): ByteArray {
    val content = ByteArrayOutputStream()
    val part = ByteArray(64 * 1024)
    while (content.size() <= MOST_BYTES) {
        val count = from.read(part)
        if (count < 0) break
        content.write(part, 0, count)
    }
    return content.toByteArray()
}

private fun decode(content: ByteArray): String {
    val start = content.take(3).map { it.toInt() and 0xFF }
    return when {
        start.take(2) == listOf(0xFF, 0xFE) || start.take(2) == listOf(0xFE, 0xFF) -> String(content, Charsets.UTF_16)
        start == listOf(0xEF, 0xBB, 0xBF) -> String(content, 3, content.size - 3, Charsets.UTF_8)
        else -> try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString()
        } catch (_: CharacterCodingException) {
            String(content, Charset.forName("windows-1252"))
        }
    }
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
