package app.ketchi

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import org.json.JSONException
import org.json.JSONObject

/**
 * The partner's movie, kept on this device while it is being watched. What has arrived is played from here, so a slow or lost
 * connection matters less and less, and the next time only the rest has to come. Android hides the file from every app until
 * it is whole, and deletes it by itself if nobody goes on with it for a week.
 */
class KeptMovie private constructor(
    private val context: Context, private val info: MovieInfo, private val uri: Uri, private val note: File,
    private val file: ParcelFileDescriptor, val pieces: Pieces,
    /** It was whole before, and is an ordinary movie here already. */
    val isDone: Boolean = false,
) {
    private val input = FileInputStream(file.fileDescriptor).channel
    private val output = FileOutputStream(file.fileDescriptor).channel
    private var unwritten = 0
    private var full = false

    val isWhole get() = pieces.missing == 0

    /** There is no room any more. What's here stays useful. */
    val isStuck get() = full

    /** From [at] to the end of its piece, or null if that hasn't arrived. */
    fun read(at: Long): ByteArray? {
        val piece = (at / pieces.length).toInt()
        if (piece >= pieces.count || !pieces.has(piece)) return null
        val skip = (at % pieces.length).toInt()
        val content = ByteBuffer.allocate(pieces.lengthOf(piece) - skip)
        while (content.hasRemaining()) if (input.read(content, at + content.position()) < 0) return null
        return content.array()
    }

    /** Returns whether that was the last one. */
    fun write(piece: Int, content: ByteArray): Boolean {
        if (content.size != pieces.lengthOf(piece) || pieces.has(piece)) return false
        try {
            val from = ByteBuffer.wrap(content)
            val start = piece.toLong() * pieces.length
            while (from.hasRemaining()) output.write(from, start + from.position())
        } catch (e: IOException) {
            Log.w("KetChi", "no room for the rest of the movie", e)
            full = true
            return false
        }
        pieces.mark(piece)
        if (++unwritten >= NOTE_EVERY || isWhole) remember()
        return isWhole
    }

    /** First the pieces, then the note that they are here: a sudden end must not leave it claiming too much. */
    private fun remember() {
        unwritten = 0
        try {
            output.force(false)
            save(note, uri, pieces, done = false)
        } catch (e: IOException) {
            Log.w("KetChi", "the movie will have to come again", e)
        }
    }

    /** All of it is here. From now on it is an ordinary movie on this device. Call it from a background thread. */
    fun finish(): Boolean {
        if (Native.fingerprint(file.fd) != info.fingerprint) {
            Log.w("KetChi", "the kept movie isn't the partner's")
            note.delete()
            context.contentResolver.delete(uri, null, null)
            return false
        }
        context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        save(note, uri, pieces, done = true)
        return true
    }

    fun close() {
        if (unwritten > 0) remember()
        try {
            file.close()
        } catch (_: IOException) {
            // Nothing is lost.
        }
    }

    companion object {
        /** The same as MOVIE_PIECE in rust/core. */
        const val PIECE = 512 * 1024
        private const val NOTE_EVERY = 16 // 8 MB

        /** What other things on this device need. */
        private const val SPARE = 2_000_000_000L

        /** Goes on where it stopped, or begins. Null when there's no room, or it isn't an ordinary movie file: then it only streams. */
        fun open(context: Context, info: MovieInfo, size: Long): KeptMovie? = try {
            val folder = File(context.filesDir, "kept").apply(File::mkdirs)
            val note = File(folder, "${info.fingerprint.filter(Char::isLetterOrDigit).take(64)}-$size")
            goOn(context, info, note, size) ?: begin(context, info, note, size)
        } catch (e: IOException) {
            Log.w("KetChi", "streaming without keeping", e)
            null
        } catch (e: RuntimeException) {
            Log.w("KetChi", "streaming without keeping", e) // Android's list of movies refused
            null
        }

        /** A partner's movie that has arrived completely. Then nobody has to wait for the partner to watch it. */
        fun whole(context: Context, name: String): Uri? = File(context.filesDir, "kept").listFiles().orEmpty().firstNotNullOfOrNull { note ->
            try {
                val json = JSONObject(note.readText())
                val uri = Uri.parse(json.getString("uri"))
                uri.takeIf { json.getBoolean("done") && nameOf(context, uri) == name }
            } catch (_: JSONException) {
                null
            } catch (_: IOException) {
                null
            } catch (_: RuntimeException) {
                null // Android's list of movies refused
            }
        }

        /** Null when it was deleted, also while it is still in the trash. */
        private fun nameOf(context: Context, uri: Uri): String? {
            val columns = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.IS_TRASHED)
            return context.contentResolver.query(uri, columns, null, null, null)
                ?.use { if (it.moveToFirst() && it.getInt(1) == 0) it.getString(0) else null }
        }

        private fun goOn(context: Context, info: MovieInfo, note: File, size: Long): KeptMovie? {
            if (!note.exists()) return null
            return try {
                val json = JSONObject(note.readText())
                val uri = Uri.parse(json.getString("uri"))
                val marks = Base64.decode(json.getString("pieces"), Base64.NO_WRAP)
                val file = context.contentResolver.openFileDescriptor(uri, if (json.getBoolean("done")) "r" else "rw") ?: return null
                KeptMovie(context, info, uri, note, file, Pieces(size, PIECE, marks), json.getBoolean("done"))
            } catch (_: JSONException) {
                null
            } catch (_: IOException) {
                null // someone deleted it
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        private fun begin(context: Context, info: MovieInfo, note: File, size: Long): KeptMovie? {
            if (Environment.getExternalStorageDirectory().usableSpace < size + SPARE) return null
            val name = info.name.substringAfterLast('/').ifEmpty { return null }
            val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                ?.takeIf { it.startsWith("video/") } ?: return null
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, type)
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/KetChi")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            val file = context.contentResolver.openFileDescriptor(uri, "rw") ?: return null
            val pieces = Pieces(size, PIECE)
            save(note, uri, pieces, done = false)
            return KeptMovie(context, info, uri, note, file, pieces)
        }

        private fun save(note: File, uri: Uri, pieces: Pieces, done: Boolean) {
            val marks = Base64.encodeToString(pieces.marks(), Base64.NO_WRAP)
            val new = File(note.path + ".new")
            new.writeText(JSONObject().put("uri", uri.toString()).put("done", done).put("pieces", marks).toString())
            if (!new.renameTo(note)) throw IOException("the note can't be replaced")
        }
    }
}
