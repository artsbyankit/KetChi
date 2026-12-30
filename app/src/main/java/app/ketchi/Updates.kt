package app.ketchi

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.json.JSONException
import org.json.JSONObject

/**
 * Asks GitHub at most once a day whether there is a newer KetChi, and fetches it if the viewer wants. It sends nothing about the
 * viewer. Android itself asks before anything is installed.
 */
object Updates {
    /** The same names every time, so these always lead to the newest one. */
    private val file get() = if (BuildConfig.APPLICATION_ID.startsWith("app.ketchi.tv")) "KetChi-TV.apk" else "KetChi.apk"
    private val download get() = "https://github.com/artsbyankit/KetChi/releases/latest/download/$file"
    private const val MOST_BYTES = 400_000_000L
    private const val DONE = "app.ketchi.UPDATE"
    private const val LATEST = "https://api.github.com/repos/artsbyankit/KetChi/releases/latest"
    private const val DAY_MS = 24 * 60 * 60_000L

    /** The newer version's name, or null. Call it from a background thread. */
    fun newer(context: Context, now: Boolean = false): String? {
        val kept = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
        val time = System.currentTimeMillis()
        if (now || time - kept.getLong("asked", 0) !in 0..DAY_MS) {
            val latest = ask()
            if (latest != null) kept.edit().putLong("asked", time).putString("latest", latest).apply()
        }
        return kept.getString("latest", null)?.takeIf { isNewer(it, BuildConfig.VERSION_NAME) }
    }

    enum class Problem { NO_INTERNET, NO_ROOM, NOT_OURS }

    /**
     * Fetches the newest KetChi and hands it to Android, which shows its own question. [part] goes from 0 to 1, and stops the
     * download by returning false. Call it from a background thread. Returns what went wrong, or null.
     */
    fun install(context: Context, part: (Float) -> Boolean): Problem? {
        val target = File(context.cacheDir, "update.apk")
        try {
            val wanted = open("$download.sha256").inputStream.bufferedReader().use { it.readText() }.trim().take(64).lowercase()
            val connection = open(download)
            val size = connection.contentLengthLong
            if (size !in 1..MOST_BYTES) return Problem.NO_INTERNET
            // Once as a file, and once more while Android installs it.
            if (context.cacheDir.usableSpace < 3 * size) return Problem.NO_ROOM
            val hash = MessageDigest.getInstance("SHA-256")
            connection.inputStream.use { from ->
                target.outputStream().use { to ->
                    val piece = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val count = from.read(piece)
                        if (count < 0) break
                        hash.update(piece, 0, count)
                        to.write(piece, 0, count)
                        done += count
                        if (!part(done / size.toFloat())) return null
                    }
                }
            }
            // It has to be what was published, and signed with our key. Android checks the key as well.
            if (hash.digest().joinToString("") { "%02x".format(it) } != wanted || !isOurs(context, target)) return Problem.NOT_OURS
            handOver(context, target)
            return null
        } catch (e: IOException) {
            Log.w("KetChi", "no update", e)
            return Problem.NO_INTERNET
        } finally {
            target.delete()
        }
    }

    private fun isOurs(context: Context, file: File): Boolean {
        val packages = context.packageManager
        val what = PackageManager.GET_SIGNING_CERTIFICATES
        val new = packages.getPackageArchiveInfo(file.path, what) ?: return false
        val now = packages.getPackageInfo(context.packageName, what)
        val ours = now.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        return new.packageName == context.packageName && new.longVersionCode >= now.longVersionCode &&
            ours.isNotEmpty() && new.signingInfo?.apkContentsSigners?.toSet() == ours
    }

    private fun handOver(context: Context, file: File) {
        val app = context.applicationContext
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(file.length())
        }
        // Android answers that it wants to ask the viewer, and with what.
        ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
            override fun onReceive(from: Context, answer: Intent) {
                if (answer.getIntExtra(PackageInstaller.EXTRA_STATUS, -1) != PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    return app.unregisterReceiver(this)
                }
                @Suppress("DEPRECATION") // the new way needs Android 13
                val question = answer.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                app.startActivity(question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }, IntentFilter(DONE), ContextCompat.RECEIVER_NOT_EXPORTED)
        installer.openSession(installer.createSession(params)).use { session ->
            session.openWrite("KetChi", 0, file.length()).use { to ->
                file.inputStream().use { it.copyTo(to, 64 * 1024) }
                session.fsync(to)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val answer = PendingIntent.getBroadcast(app, 1, Intent(DONE).setPackage(app.packageName), flags)
            session.commit(answer.intentSender)
        }
    }

    /** The page where Android lets KetChi install, which it asks for once. */
    fun allowPage(context: Context) = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
    fun mayInstall(context: Context) = context.packageManager.canRequestPackageInstalls()

    private fun open(address: String) = (URL(address).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 30_000
        setRequestProperty("User-Agent", "KetChi")
    }

    private fun ask(): String? = try {
        val connection = URL(LATEST).openConnection() as HttpURLConnection
        connection.connectTimeout = 8_000
        connection.readTimeout = 8_000
        connection.setRequestProperty("User-Agent", "KetChi")
        val answer = connection.inputStream.bufferedReader().use { it.readText() }
        JSONObject(answer).getString("tag_name").removePrefix("v").takeIf { it.matches(Regex("[0-9]+(\\.[0-9]+)*")) }
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    }

    private fun isNewer(one: String, other: String): Boolean {
        val (a, b) = listOf(one, other).map { version -> version.split('.').map { it.toIntOrNull() ?: 0 } }
        for (index in 0 until maxOf(a.size, b.size)) {
            val difference = a.getOrElse(index) { 0 } - b.getOrElse(index) { 0 }
            if (difference != 0) return difference > 0
        }
        return false
    }
}
