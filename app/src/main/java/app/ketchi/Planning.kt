package app.ketchi

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.IOException
import java.util.TimeZone
import org.json.JSONObject

/** A movie file as the partner needs to know it. The field names match `Movie` in rust/core. */
class MovieInfo(val name: String, val fingerprint: String, val duration: Long?, val height: Int?, val audioTracks: Int?) {
    fun toJson(): JSONObject = JSONObject()
        .put("name", name)
        .put("fingerprint", fingerprint)
        .put("duration", duration ?: JSONObject.NULL)
        .put("height", height ?: JSONObject.NULL)
        .put("audioTracks", audioTracks ?: JSONObject.NULL)

    companion object {
        fun fromJson(json: JSONObject) = MovieInfo(
            name = json.getString("name"),
            fingerprint = json.getString("fingerprint"),
            duration = if (json.isNull("duration")) null else json.getLong("duration"),
            height = if (json.isNull("height")) null else json.getInt("height"),
            audioTracks = if (json.isNull("audioTracks")) null else json.getInt("audioTracks"),
        )
    }
}

enum class Match { SAME_FILE, SAME_LENGTH, DIFFERENT }

/** A movie date. [match] is only known once both phones have a movie. */
class Plan(
    val date: Long?,
    val partnerZone: TimeZone?,
    val partnerMovie: MovieInfo?,
    val match: Match?,
    /** The partner has KetChi open right now. */
    val online: Boolean,
    /** They are in the movie already. */
    val watching: Boolean,
    /** They use a browser, which can't send or receive a whole movie. */
    val partnerIsWeb: Boolean = false,
)

sealed interface PlanResult {
    class Known(val plan: Plan) : PlanResult
    data object Offline : PlanResult
    data object Full : PlanResult
}

/** Reads enough of the file to recognise it anywhere. Call it from a background thread. */
fun readMovieInfo(context: Context, uri: Uri, name: String): MovieInfo? {
    val fingerprint = try {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { Native.fingerprint(it.fd) }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } ?: return null

    var duration: Long? = null
    var height: Int? = null
    val details = MediaMetadataRetriever()
    try {
        details.setDataSource(context, uri)
        duration = details.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        height = details.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
    } catch (_: RuntimeException) {
        // An unusual format. The fingerprint is what matters most.
    } finally {
        details.release()
    }

    val tracks = MediaExtractor()
    val audioTracks = try {
        tracks.setDataSource(context, uri, null)
        (0 until tracks.trackCount).count {
            tracks.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        }
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null // some damaged files upset it in other ways
    } finally {
        tracks.release()
    }
    return MovieInfo(name.take(200), fingerprint, duration, height, audioTracks)
}

/**
 * Tells the partner how far we are, and returns how far they are. [date] is a new date, 0 to
 * remove it, or null to leave it. Call it from a background thread.
 */
fun updatePlan(relay: String, code: String, clientId: String, movie: MovieInfo?, date: Long?, watching: Boolean): PlanResult {
    val me = JSONObject().put("zone", TimeZone.getDefault().id).put("movie", movie?.toJson() ?: JSONObject.NULL)
    val update = JSONObject().put("me", me).put("date", date ?: JSONObject.NULL).put("watching", watching)
    return ask(relay, code, clientId, update)
}

/** Only looks, so the partner doesn't think we have KetChi open. */
fun lookAtPlan(relay: String, code: String, clientId: String): PlanResult {
    val me = JSONObject().put("zone", TimeZone.getDefault().id).put("movie", JSONObject.NULL)
    return ask(relay, code, clientId, JSONObject().put("me", me).put("date", JSONObject.NULL).put("peek", true))
}

private fun ask(relay: String, code: String, clientId: String, update: JSONObject): PlanResult {
    val answer = Native.updatePlan(relay, code, clientId, update.toString()) ?: return PlanResult.Offline
    if (answer == "full") return PlanResult.Full

    val json = JSONObject(answer)
    val partner = json.optJSONObject("partner")
    return PlanResult.Known(
        Plan(
            date = if (json.isNull("date")) null else json.getLong("date"),
            partnerZone = partner?.let { TimeZone.getTimeZone(it.getString("zone")) },
            partnerMovie = partner?.optJSONObject("movie")?.let(MovieInfo::fromJson),
            match = when (json.optString("match")) {
                "sameFile" -> Match.SAME_FILE
                "sameLength" -> Match.SAME_LENGTH
                "different" -> Match.DIFFERENT
                else -> null
            },
            online = json.optBoolean("online"),
            watching = json.optBoolean("watching"),
            partnerIsWeb = partner?.optBoolean("web") == true,
        ),
    )
}
