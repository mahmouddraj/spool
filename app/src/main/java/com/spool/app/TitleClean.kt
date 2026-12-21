package com.spool.app

/** Tidies messy track titles: "(Official Video)", "[HD]", leading track numbers, a repeated artist prefix. */
object TitleClean {
    private val NOISE = Regex(
        """\s*[(\[][^)\]]*\b(official|lyrics?|lyric video|audio|video|visuali[sz]er|hd|hq|4k|remaster(ed)?|music video|full album)\b[^)\]]*[)\]]""",
        RegexOption.IGNORE_CASE
    )
    private val LEAD = Regex("""^\s*\d{1,3}\s*[-–._)]\s+""")
    private val TOPIC = Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE)
    private val SPACES = Regex("""\s{2,}""")

    fun clean(title: String): String {
        var s = title.replace('_', ' ')
        repeat(2) { s = NOISE.replace(s, "") }
        s = LEAD.replace(s, "")
        s = TOPIC.replace(s, "")
        s = SPACES.replace(s, " ").trim(' ', '-', '–', '|')
        return s.ifBlank { title.trim() }
    }

    private val NUM = Regex("""(\d+)|(\D+)""")

    /** Sorts so "Chapter 2" comes before "Chapter 10". */
    fun naturalCompare(a: String, b: String): Int {
        val x = NUM.findAll(a.lowercase()).map { it.value }.toList()
        val y = NUM.findAll(b.lowercase()).map { it.value }.toList()
        for (i in 0 until minOf(x.size, y.size)) {
            val p = x[i]; val q = y[i]
            val c = if (p[0].isDigit() && q[0].isDigit()) p.toBigInteger().compareTo(q.toBigInteger()) else p.compareTo(q)
            if (c != 0) return c
        }
        return x.size - y.size
    }

    fun addNumbers(files: List<YotoFile>) {
        val width = if (files.size >= 10) 2 else 1
        files.forEachIndexed { i, f -> f.title = "%0${width}d – %s".format(i + 1, LEAD.replace(f.title, "").trim()) }
    }

    fun removeNumbers(files: List<YotoFile>) {
        files.forEach { f -> f.title = LEAD.replace(f.title, "").trim().ifBlank { f.title } }
    }

    fun apply(files: List<YotoFile>) {
        val cleaned = files.map { clean(it.title) }
        var out = cleaned
        // The same "Artist - " in front of most titles is noise on a single playlist
        if (cleaned.size >= 3) {
            val prefixes = cleaned.filter { it.contains(" - ") }.map { it.substringBefore(" - ") }.filter { it.isNotBlank() }
            val top = prefixes.groupingBy { it }.eachCount().maxByOrNull { it.value }
            if (top != null && top.value >= cleaned.size * 0.8) {
                out = cleaned.map {
                    if (it.startsWith(top.key + " - ")) it.removePrefix(top.key + " - ").trim().ifBlank { it } else it
                }
            }
        }
        files.forEachIndexed { i, f -> f.title = out[i] }
    }
}
