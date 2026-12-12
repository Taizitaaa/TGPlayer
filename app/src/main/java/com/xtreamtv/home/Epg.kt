package com.xtreamtv.home

import android.util.Xml
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPInputStream

/** Um programa da grade. Horários em milissegundos (UTC). */
data class Programme(val title: String, val startMs: Long, val stopMs: Long, val desc: String = "")

/**
 * Deixa a grade sem sobreposição: ordena por início, descarta programas inválidos (fim <= início) e duplicados
 * com o mesmo início, e quando um programa começa antes do anterior terminar, encurta o anterior.
 * Guias com horários repetidos/cruzados faziam os títulos serem desenhados um em cima do outro.
 */
fun List<Programme>.flattened(): List<Programme> {
    val out = ArrayList<Programme>(size)
    for (p in sortedWith(compareBy({ it.startMs }, { it.stopMs }))) {
        if (p.stopMs <= p.startMs) continue
        val last = out.lastOrNull()
        when {
            last == null || p.startMs >= last.stopMs -> out += p
            p.startMs == last.startMs -> {}                         // duplicado no mesmo início: mantém o primeiro
            else -> { out[out.lastIndex] = last.copy(stopMs = p.startMs); out += p }
        }
    }
    return out
}

/** O que está passando agora e o que vem depois num canal. */
data class EpgNow(val now: Programme?, val next: Programme?) {
    fun text(): String {
        val f = SimpleDateFormat("HH:mm", Locale.getDefault())
        fun hm(ms: Long) = f.format(ms)
        return buildList {
            now?.let { add("Agora: ${it.title}  ${hm(it.startMs)}–${hm(it.stopMs)}") }
            next?.let { add("Depois: ${it.title}  ${hm(it.startMs)}") }
        }.joinToString("\n")
    }

    companion object {
        fun from(list: List<Programme>, nowMs: Long = System.currentTimeMillis()): EpgNow? {
            val sorted = list.sortedBy { it.startMs }
            val cur = sorted.firstOrNull { it.startMs <= nowMs && it.stopMs > nowMs }
            val nxt = sorted.firstOrNull { it.startMs >= (cur?.stopMs ?: nowMs) && it.startMs > nowMs }
            return if (cur == null && nxt == null) null else EpgNow(cur, nxt)
        }
    }
}

/** Lê guias XMLTV (.xml ou .xml.gz) guardando só o que importa para "agora" e as próximas horas. */
object Xmltv {
    private const val HORIZON_MS = 12 * 3600_000L
    private const val CACHE_TTL_MS = 3 * 3600_000L

    /** Baixa e interpreta as URLs, com cache em disco. Chame fora da thread principal. */
    fun load(urls: List<String>, http: OkHttpClient, cacheDir: File): Map<String, List<Programme>> {
        val key = urls.joinToString("|").hashCode().toUInt().toString(16)
        val cache = File(cacheDir, "epg2_$key.tsv")
        val now = System.currentTimeMillis()
        if (cache.isFile && now - cache.lastModified() < CACHE_TTL_MS) {
            runCatching { return readCache(cache, now) }
        }
        val out = HashMap<String, MutableList<Programme>>()
        for (u in urls) {
            runCatching {
                http.newCall(Request.Builder().url(u).build()).execute().use { r ->
                    val body = r.body ?: return@use
                    val bis = BufferedInputStream(body.byteStream())
                    bis.mark(2)
                    val b0 = bis.read(); val b1 = bis.read()
                    bis.reset()
                    val input: InputStream = if (b0 == 0x1f && b1 == 0x8b) GZIPInputStream(bis) else bis
                    parse(input, now, out)
                }
            }
        }
        out.values.forEach { l -> l.sortBy { it.startMs } }
        if (out.isNotEmpty()) runCatching { writeCache(cache, out) }
        return out
    }

    private fun writeCache(f: File, m: Map<String, List<Programme>>) {
        f.bufferedWriter().use { w ->
            m.forEach { (ch, l) -> l.forEach {
                w.write("$ch\t${it.startMs}\t${it.stopMs}\t${it.title.replace('\t', ' ').replace('\n', ' ')}\t${it.desc.replace('\t', ' ').replace('\n', ' ')}\n")
            } }
        }
    }

    private fun readCache(f: File, now: Long): Map<String, List<Programme>> {
        val out = HashMap<String, MutableList<Programme>>()
        f.forEachLine { line ->
            val p = line.split('\t', limit = 5)
            if (p.size >= 4) {
                val stop = p[2].toLongOrNull() ?: return@forEachLine
                if (stop > now) out.getOrPut(p[0]) { ArrayList() } +=
                    Programme(p[3], p[1].toLongOrNull() ?: return@forEachLine, stop, p.getOrNull(4).orEmpty())
            }
        }
        return out
    }

    fun parse(input: InputStream, now: Long, out: MutableMap<String, MutableList<Programme>>) {
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        p.setInput(input, null)
        var inProg = false
        var channel = ""; var start = 0L; var stop = 0L; var title = ""; var desc = ""
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "programme" -> {
                        inProg = true
                        channel = p.getAttributeValue(null, "channel").orEmpty().lowercase()
                        start = time(p.getAttributeValue(null, "start").orEmpty())
                        stop = time(p.getAttributeValue(null, "stop").orEmpty())
                        title = ""; desc = ""
                    }
                    "title" -> if (inProg && title.isEmpty()) title = p.nextText()
                    "desc" -> if (inProg && desc.isEmpty()) desc = p.nextText()
                }
                XmlPullParser.END_TAG -> if (p.name == "programme") {
                    inProg = false
                    if (channel.isNotEmpty() && stop > now && start < now + HORIZON_MS && title.isNotBlank())
                        out.getOrPut(channel) { ArrayList() } += Programme(title.trim(), start, stop, desc.trim().take(300))
                }
            }
            ev = p.next()
        }
    }

    private val withZone = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
    private val utc = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    /** "20261206210000 +0000" (ou sem fuso, tratado como UTC). 0 se inválido. */
    private fun time(raw: String): Long {
        var s = raw.trim()
        return try {
            if (s.length > 14) {
                if (s[14] != ' ') s = s.substring(0, 14) + " " + s.substring(14)
                withZone.parse(s)!!.time
            } else utc.parse(s)!!.time
        } catch (e: Exception) { 0L }
    }
}
