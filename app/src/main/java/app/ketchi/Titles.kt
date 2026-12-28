package app.ketchi

import java.util.Calendar

/** Where a file's name stops being the movie's. */
private val technical = Regex(
    "[\\[(]|\\b(\\d{3,4}p|4k|uhd|web|web-?dl|web-?rip|blu-?ray|b[rd]rip|hd-?rip|dvd-?rip|dvd|hdtv|[xh] ?26[45]|hevc|avc|av1|10 ?bit|hdr\\d*|remux|repack|aac.*|dts.*|ddp?\\d.*)\\b",
    RegexOption.IGNORE_CASE,
)
private val years = Regex("\\b(19|20)\\d\\d\\b")

/** Many files are called "The.Movie.2026.1080p.x264-Someone.mkv". Gives the title, and the year if it's there. */
fun titleAndYear(file: String): Pair<String, String?> {
    val name = file.replace(Regex("\\.[A-Za-z0-9]{2,4}$"), "")
    val dotted = name.count { it == '.' || it == '_' } > name.count { it == ' ' }
    val words = if (dotted) name.replace('.', ' ').replace('_', ' ') else name
    val latest = Calendar.getInstance().get(Calendar.YEAR) + 1
    val end = technical.findAll(words).firstOrNull { it.range.first > 0 && !it.value.startsWith("(") }?.range?.first ?: words.length
    // "Blade Runner 2049 2017" is from 2017, and a movie called "1917" has a title.
    val year = years.findAll(words).lastOrNull { it.range.first in 1 until end && it.value.toInt() <= latest }
    val title = words.take(year?.range?.first ?: end).trim(' ', '-', '(', '[', '.')
    return if (title.isEmpty()) words to null else title to year?.value
}

fun titleOf(file: String) = titleAndYear(file).first
