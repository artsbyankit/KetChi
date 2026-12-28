package app.ketchi

/**
 * A second language below the first, for example for whoever is learning it. Players show one subtitle track at
 * a time, so this reads the file itself.
 */
class SecondSubtitles private constructor(private val lines: List<Line>) {
    private class Line(val from: Long, val to: Long, val words: String)

    /** What to show at [position], or nothing. */
    fun at(position: Long): String {
        // The last line that has begun. Lines may overlap a little, then the newer one counts.
        var low = 0
        var high = lines.size
        while (low < high) {
            val middle = (low + high) / 2
            if (lines[middle].from <= position) low = middle + 1 else high = middle
        }
        return lines.getOrNull(low - 1)?.takeIf { position < it.to }?.words.orEmpty()
    }

    companion object {
        private val TIME = Regex("(?:(\\d+):)?(\\d{1,2}):(\\d{1,2})[.,](\\d{1,3})")
        private val STYLE = Regex("<[^>]*>|\\{[^}]*\\}")

        /** Reads SubRip, WebVTT and SubStation files. Null when there is nothing to show in it. */
        fun read(content: String): SecondSubtitles? {
            val lines = if ("[Events]" in content) readSubStation(content) else readBlocks(content)
            return lines.filter { it.words.isNotBlank() && it.to > it.from }.sortedBy(Line::from)
                .takeIf(List<Line>::isNotEmpty)?.let(::SecondSubtitles)
        }

        private fun readBlocks(content: String): List<Line> = content.replace("\r", "").split(Regex("\n\\s*\n")).mapNotNull { block ->
            val rows = block.trim('\n', '\uFEFF').split('\n')
            val at = rows.indexOfFirst { "-->" in it }
            if (at < 0) return@mapNotNull null
            val times = TIME.findAll(rows[at]).map(::millis).toList()
            if (times.size < 2) null else Line(times[0], times[1], clean(rows.drop(at + 1).joinToString("\n")))
        }

        private fun readSubStation(content: String): List<Line> = content.lines().filter { it.startsWith("Dialogue:") }.mapNotNull { row ->
            val parts = row.substringAfter(':').split(',', limit = 10)
            val times = parts.drop(1).take(2).mapNotNull { TIME.find(it)?.let(::millis) }
            if (parts.size < 10 || times.size < 2) null else Line(times[0], times[1], clean(parts[9].replace("\\N", "\n").replace("\\n", " ")))
        }

        private fun millis(time: MatchResult): Long {
            val (hours, minutes, seconds, part) = time.destructured
            val whole = (hours.toLongOrNull() ?: 0) * 3_600 + minutes.toLong() * 60 + seconds.toLong()
            return whole * 1_000 + part.padEnd(3, '0').toLong()
        }

        private fun clean(words: String) = words.replace(STYLE, "").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").trim()
    }
}
