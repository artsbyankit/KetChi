package app.ketchi

import java.io.File
import java.util.Locale

private const val LEVELS = 3

/** Enough for any film's folder, and quick even where thousands of photos are. */
private const val MOST_FILES = 4_000
private val SUBTITLES = setOf("srt", "vtt", "ass", "ssa")
private val VIDEOS = setOf("mkv", "mp4", "m4v", "webm", "avi", "mov", "ts", "3gp")

/**
 * Subtitles for [movie] in the folders inside its own, up to three deep, and then up to three above it. Downloads often keep them
 * in a folder of their own, with names such as "2_English.srt" that say nothing about the movie. Those only count if the movie
 * has that place to itself, so nobody gets the words of another one. Call it from a background thread.
 */
fun nearbySubtitles(movie: File, languages: List<Locale> = listOf(Locale.getDefault(), Locale.ENGLISH)): File? {
    var folder = movie.parentFile ?: return null
    val title = movie.nameWithoutExtension.lowercase()
    repeat(LEVELS + 1) {
        val near = filesIn(folder)
        val subtitles = near.filter { it.extension.lowercase() in SUBTITLES }
        val named = subtitles.filter { belongsTo(title, it.nameWithoutExtension) || it.parentFile?.name?.lowercase() == title }
        best(named, languages)?.let { return it }
        val others = near.any { it != movie && it.extension.lowercase() in VIDEOS && it.length() > movie.length() / 10 } // not a sample
        if (!others && !isShared(folder)) best(subtitles, languages)?.let { return it }
        if (isShared(folder)) return null // above it is the whole storage
        folder = folder.parentFile ?: return null
    }
    return null
}

/** "Film.en" and "Film" belong to "film", "Film2" doesn't. */
private fun belongsTo(title: String, name: String) =
    name.lowercase().let { it.startsWith(title) && it.getOrNull(title.length)?.isLetterOrDigit() != true }

/** Such as Download or Movies, where everything ends up. "/storage/emulated/0/Download" and "/storage/1234-ABCD/Movies". */
private fun isShared(folder: File): Boolean {
    val parts = folder.path.trim('/').split('/')
    if (parts.firstOrNull() != "storage") return parts.size < 2
    return parts.size <= if (parts.getOrNull(1) == "emulated") 4 else 3
}

private fun filesIn(top: File): List<File> {
    val found = mutableListOf<File>()
    var folders = listOf(top)
    repeat(LEVELS + 1) {
        val next = mutableListOf<File>()
        for (folder in folders) {
            for (file in folder.listFiles().orEmpty()) {
                if (found.size >= MOST_FILES) return found
                if (file.isHidden || file.name == "Android") continue
                if (file.isDirectory) next += file else found += file
            }
        }
        folders = next
    }
    return found
}

/** In the first of [languages] that there is. Complete ones come before those that only have the foreign parts. */
private fun best(files: List<File>, languages: List<Locale>): File? = files.minWithOrNull(
    compareBy({ file -> rank(file, languages) }, { "forced" in it.name.lowercase() }, { it.path.length }, { it.path }),
)

private fun rank(file: File, languages: List<Locale>): Int {
    val words = file.nameWithoutExtension.lowercase().split(Regex("[^\\p{L}]+")).toSet()
    val found = languages.indexOfFirst { language ->
        val names = setOf(
            language.language, runCatching { language.isO3Language }.getOrDefault(""),
            language.getDisplayLanguage(Locale.ENGLISH).lowercase(), language.getDisplayLanguage(language).lowercase(),
        )
        words.any { it.isNotEmpty() && it in names }
    }
    return if (found < 0) languages.size else found
}
