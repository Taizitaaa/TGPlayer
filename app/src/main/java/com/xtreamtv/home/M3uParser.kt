package com.xtreamtv.home

enum class Kind { LIVE, MOVIE, SERIES }

data class M3uEntry(
    val name: String, val url: String, val logo: String?, val group: String, val kind: Kind,
    val tvgId: String? = null
)

object M3uParser {
    private val attr = Regex("([\\w-]+)=\"([^\"]*)\"")
    private val movieGroup = Regex("(?i)(filme|movie|vod|cinema|lan[cç]amento)")
    private val seriesGroup = Regex("(?i)(s[eé]rie|series|temporada|season|novela)")
    private val episodeTag = Regex("""(?i)\s*[-–]?\s*\bS\d{1,2}\s*[.\s]?E\d{1,3}\b.*$""")

    private val seasonEp = Regex("""(?i)\bS(\d{1,2})\s*[.\s]?E(\d{1,3})\b""")

    fun parse(text: String): List<M3uEntry> = parse(text.lineSequence())

    /** [onHeader] recebe a linha #EXTM3U (que pode trazer url-tvg com o endereço do guia). */
    fun parse(lines: Sequence<String>, onHeader: (String) -> Unit = {}): List<M3uEntry> {
        val out = ArrayList<M3uEntry>()
        var name = ""; var logo: String? = null; var group = ""; var tvgId: String? = null
        var pending = false
        for (raw in lines) {
            val line = raw.trim()
            if (line.startsWith("#EXTM3U")) onHeader(line)
            else if (line.startsWith("#EXTINF")) {
                val attrs = attr.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                logo = attrs["tvg-logo"]?.takeIf { it.isNotBlank() }
                tvgId = attrs["tvg-id"]?.takeIf { it.isNotBlank() }
                group = attrs["group-title"].orEmpty()
                name = line.substringAfterLast(',').trim().ifBlank { attrs["tvg-name"].orEmpty() }
                pending = true
            } else if (pending && line.isNotEmpty() && !line.startsWith("#")) {
                out += M3uEntry(name, line, logo, group.ifBlank { "Outros" }, kindOf(line, group, name), tvgId)
                pending = false
            }
        }
        return out
    }

    private fun kindOf(url: String, group: String, name: String) = when {
        "/movie/" in url -> Kind.MOVIE
        "/series/" in url -> Kind.SERIES
        episodeTag.containsMatchIn(name) -> Kind.SERIES
        seriesGroup.containsMatchIn(group) -> Kind.SERIES
        movieGroup.containsMatchIn(group) -> Kind.MOVIE
        else -> Kind.LIVE
    }

    /** Endereços de guia (XMLTV) declarados no cabeçalho da lista. */
    fun epgUrls(header: String): List<String> =
        attr.findAll(header).filter { it.groupValues[1].lowercase() in setOf("url-tvg", "x-tvg-url", "tvg-url") }
            .flatMap { it.groupValues[2].split(',').asSequence() }
            .map { it.trim() }.filter { it.startsWith("http", true) }.distinct().toList()

    /** "Show S01E02" -> "Show" */
    fun seriesName(name: String) = name.replace(episodeTag, "").trim().ifBlank { name }

    /** Extrai temporada/episódio de "S01E02"; (0,0) se não achar. */
    fun seasonEpisode(name: String): Pair<Int, Int> {
        val m = seasonEp.find(name) ?: return 0 to 0
        return m.groupValues[1].toInt() to m.groupValues[2].toInt()
    }
}
