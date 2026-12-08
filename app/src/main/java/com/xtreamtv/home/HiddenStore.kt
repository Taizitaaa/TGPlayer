package com.xtreamtv.home

import android.content.Context

/** Canais e categorias da TV ao vivo que a pessoa mandou ocultar (cada perfil tem os seus). */
class HiddenStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("hidden_live_" + (ProfileStore(ctx).currentId ?: ""), Context.MODE_PRIVATE)

    /** [id] é o que fica guardado; [label] é o que aparece em Configurações. */
    data class Entry(val id: String, val label: String)

    fun hideChannel(item: HomeItem) {
        val url = (item.payload as? StreamRef)?.url ?: return
        sp.edit().putString(CHANNEL + ChannelPrefs.key(url), item.title).apply()
    }

    fun hideCategory(name: String) = sp.edit().putString(CATEGORY + name, name).apply()

    fun isHidden(item: HomeItem): Boolean {
        val url = (item.payload as? StreamRef)?.url ?: return false
        return sp.contains(CHANNEL + ChannelPrefs.key(url)) || sp.contains(CATEGORY + item.subtitle)
    }

    /** Tira da lista as categorias e os canais ocultos (categoria que ficar vazia também sai). */
    fun filter(rows: List<HomeRow>): List<HomeRow> {
        if (sp.all.isEmpty()) return rows
        return rows.filterNot { sp.contains(CATEGORY + it.title) }
            .map { r -> r.copy(items = r.items.filterNot(::isHidden)) }
            .filter { it.items.isNotEmpty() }
    }

    fun entries(): List<Entry> = sp.all.keys.sorted().map { id ->
        val kind = if (id.startsWith(CATEGORY)) "Categoria" else "Canal"
        Entry(id, "$kind: ${sp.getString(id, "")}")
    }

    fun restore(ids: List<String>) = sp.edit().apply { ids.forEach { remove(it) } }.apply()

    /** Muda sempre que algo é ocultado ou volta: a tela usa para saber se precisa recarregar. */
    fun stamp(): Set<String> = sp.all.keys.toSet()

    private companion object {
        const val CATEGORY = "g:"
        const val CHANNEL = "c:"
    }
}
