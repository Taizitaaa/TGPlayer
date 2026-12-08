package com.xtreamtv.home

import android.content.Context
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

/**
 * Catálogo já pronto (canais, filmes e séries) guardado em disco, em formato binário compacto.
 *
 * Ao abrir o app, em vez de baixar e interpretar de novo milhares de itens, lê-se este arquivo
 * (rápido) e a tela aparece na hora. A atualização da lista acontece depois, em segundo plano.
 * Fica em filesDir (não em cacheDir), então o Android não apaga quando falta espaço e
 * "Limpar cache" também não leva embora. Funciona para Xtream, link M3U e arquivo M3U.
 */
object CatalogStore {
    private const val MAGIC = 0x58435331          // "XCS1"
    private const val VERSION = 2              // 2: canais passaram a guardar a logo
    private const val MAX_STR = 16 * 1024 * 1024  // proteção contra arquivo corrompido
    private const val PREFIX = "catalog_"

    /** [extras]: dados auxiliares (na M3U, os endereços do guia de programação). */
    class Saved(val rows: List<HomeRow>, val savedAt: Long, val extras: List<String>)

    private fun keyOf(cfg: SourceConfig) = (cfg.hashCode().toLong() and 0xffffffffL).toString(16)

    private fun file(ctx: Context, cfg: SourceConfig, tab: Int) =
        File(ctx.filesDir, "$PREFIX${keyOf(cfg)}_$tab.bin")

    fun save(ctx: Context, cfg: SourceConfig, tab: Int, rows: List<HomeRow>, extras: List<String> = emptyList()) {
        if (rows.isEmpty()) return
        runCatching {
            val f = file(ctx, cfg, tab)
            val tmp = File(f.path + ".tmp")
            DataOutputStream(BufferedOutputStream(tmp.outputStream(), 64 * 1024)).use { o ->
                o.writeInt(MAGIC); o.writeInt(VERSION)
                o.writeLong(System.currentTimeMillis())
                o.writeInt(extras.size); extras.forEach { o.str(it) }
                val clean = rows.map { r -> r to r.items.filter { it.payload is StreamRef || it.payload is SeriesRef } }
                    .filter { it.second.isNotEmpty() }
                o.writeInt(clean.size)
                for ((r, items) in clean) {
                    o.str(r.title); o.str(r.highlight); o.writeByte(r.style.ordinal)
                    o.writeInt(items.size)
                    items.forEach { o.item(it) }
                }
            }
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            dropOthers(ctx, keyOf(cfg))
        }
    }

    /** null se não há cópia salva, se ela está corrompida ou se foi gravada por uma versão incompatível. */
    fun load(ctx: Context, cfg: SourceConfig, tab: Int): Saved? {
        val f = file(ctx, cfg, tab)
        if (!f.isFile || f.length() < 16) return null
        return try {
            DataInputStream(BufferedInputStream(f.inputStream(), 64 * 1024)).use { i ->
                if (i.readInt() != MAGIC || i.readInt() != VERSION) throw IOException("formato")
                val savedAt = i.readLong()
                val extras = List(i.readInt().coerceIn(0, 64)) { i.str() }
                val rows = List(i.readInt().coerceIn(0, 100_000)) {
                    val title = i.str(); val hl = i.str()
                    val style = RowStyle.values().getOrElse(i.readByte().toInt()) { RowStyle.POSTER }
                    val items = List(i.readInt().coerceIn(0, 1_000_000)) { i.item() }
                    HomeRow(title, hl, style, items)
                }.filter { it.items.isNotEmpty() }
                if (rows.isEmpty()) null else Saved(rows, savedAt, extras)
            }
        } catch (e: Exception) {
            f.delete()          // corrompido (ex.: o app fechou no meio da gravação): baixa de novo
            null
        }
    }

    /** Apaga as cópias de listas antigas (quando a pessoa troca de lista). */
    private fun dropOthers(ctx: Context, keepKey: String) {
        ctx.filesDir.listFiles()?.forEach {
            if (it.name.startsWith(PREFIX) && !it.name.startsWith("$PREFIX${keepKey}_")) it.delete()
        }
    }

    /** Apaga tudo (para forçar um recarregamento completo). */
    fun clear(ctx: Context) {
        ctx.filesDir.listFiles()?.forEach { if (it.name.startsWith(PREFIX)) it.delete() }
    }

    // ---------- leitura/gravação de itens ----------

    private fun DataOutputStream.str(s: String?) {
        val b = (s ?: "").toByteArray(Charsets.UTF_8)
        writeInt(b.size); write(b)
    }

    private fun DataInputStream.str(): String {
        val n = readInt()
        if (n < 0 || n > MAX_STR) throw IOException("texto inválido")
        if (n == 0) return ""
        val b = ByteArray(n); readFully(b)
        return String(b, Charsets.UTF_8)
    }

    private fun DataOutputStream.item(it: HomeItem) {
        str(it.id); str(it.title); str(it.subtitle); str(it.imageUrl); str(it.description)
        writeBoolean(it.isSeries); writeLong(it.added)
        when (val p = it.payload) {
            is StreamRef -> { writeByte(1); str(p.url); str(p.epgId) }
            is SeriesRef -> {
                writeByte(2); str(p.seriesId)
                writeInt(p.episodes.size)
                p.episodes.forEach { e ->
                    writeInt(e.season); writeInt(e.number); str(e.title)
                    str(e.stream.url); str(e.stream.epgId); str(e.image); str(e.rating)
                }
            }
            else -> writeByte(0)
        }
    }

    private fun DataInputStream.item(): HomeItem {
        val id = str(); val title = str(); val sub = str(); val img = str(); val desc = str()
        val isSeries = readBoolean(); val added = readLong()
        val payload: Any? = when (readByte().toInt()) {
            1 -> StreamRef(str(), str())
            2 -> {
                val sid = str()
                val eps = List(readInt().coerceIn(0, 100_000)) {
                    val s = readInt(); val n = readInt(); val t = str()
                    val st = StreamRef(str(), str())
                    Episode(s, n, t, st, image = str(), rating = str())
                }
                SeriesRef(sid, eps)
            }
            else -> null
        }
        return HomeItem(id = id, title = title, subtitle = sub, imageUrl = img.ifBlank { null },
            description = desc, isSeries = isSeries, added = added, payload = payload)
    }
}
