package app.ketchi

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import java.io.IOException

/** A photo of the two of them during a call. */
class Moment(val uri: Uri, val takenAt: Long)

/** Keeps the photos in the phone's own gallery, in an album called KetChi. They go nowhere else. */
class Moments(private val context: Context) {
    private val pictures = MediaStore.Images.Media.EXTERNAL_CONTENT_URI

    /** Puts the pictures side by side and saves them. Call it from a background thread. */
    fun save(people: List<Bitmap>): Boolean {
        if (people.isEmpty()) return false
        val now = System.currentTimeMillis()
        val details = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "KetChi $now.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, ALBUM)
            put(MediaStore.Images.Media.DATE_TAKEN, now)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(pictures, details) ?: return false
        val saved = try {
            context.contentResolver.openOutputStream(uri)?.use {
                sideBySide(people).compress(Bitmap.CompressFormat.JPEG, 94, it)
            } == true
        } catch (_: IOException) {
            false
        }
        if (saved) {
            details.clear()
            details.put(MediaStore.Images.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, details, null, null)
        } else {
            context.contentResolver.delete(uri, null, null) // our own unfinished file
        }
        return saved
    }

    /** Each person fills an equal, upright part, which also suits a story. */
    private fun sideBySide(people: List<Bitmap>): Bitmap {
        val all = Bitmap.createBitmap(WIDTH * people.size, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(all)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        people.forEachIndexed { index, person ->
            val scale = maxOf(WIDTH.toFloat() / person.width, HEIGHT.toFloat() / person.height)
            val left = index * WIDTH.toFloat()
            canvas.save()
            canvas.clipRect(left, 0f, left + WIDTH, HEIGHT.toFloat())
            val place = Matrix().apply {
                setScale(scale, scale)
                postTranslate(left + (WIDTH - person.width * scale) / 2, (HEIGHT - person.height * scale) / 2)
            }
            canvas.drawBitmap(person, place, paint)
            canvas.restore()
        }
        return all
    }

    /** Newest first. Call it from a background thread. */
    fun all(): List<Moment> {
        val columns = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_TAKEN)
        val ours = "${MediaStore.Images.Media.RELATIVE_PATH} = ?"
        val newest = "${MediaStore.Images.Media.DATE_TAKEN} DESC"
        return context.contentResolver.query(pictures, columns, ours, arrayOf("$ALBUM/"), newest)?.use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    add(Moment(ContentUris.withAppendedId(pictures, rows.getLong(0)), rows.getLong(1)))
                }
            }
        }.orEmpty()
    }

    fun picture(moment: Moment): Bitmap? = try {
        context.contentResolver.loadThumbnail(moment.uri, Size(448, 256), null)
    } catch (_: IOException) {
        null
    }

    private companion object {
        val ALBUM = "${Environment.DIRECTORY_PICTURES}/KetChi"
        const val WIDTH = 720
        const val HEIGHT = 960
    }
}
