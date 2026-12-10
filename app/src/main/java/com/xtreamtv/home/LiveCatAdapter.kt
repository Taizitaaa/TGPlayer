package com.xtreamtv.home

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.xtreamtv.R

/**
 * Barra lateral de categorias da aba Canais (lista vertical, estilo tvOS). Cada item mostra ícone, nome e quantidade.
 * Depois de "Todos os canais" entra o rótulo "Categorias". [onFocus] dispara ao passar o foco;
 * [onClick] ao confirmar (OK/toque).
 */
class LiveCatAdapter(
    private val cats: List<Entry>,
    private var selected: Int,
    private val onFocus: (Int) -> Unit,
    private val onClick: (Int) -> Unit,
    private val onLongClick: (Int) -> Unit = {}
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    /** [index] 0 = todos os canais; n = categoria n. [logos] não é mais exibido (campo mantido por compatibilidade). */
    data class Entry(val index: Int, val name: String, val count: Int, val logos: List<String> = emptyList())

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val name: TextView = v.findViewById(R.id.catName)
        val count: TextView = v.findViewById(R.id.catCount)
    }

    class HeaderVH(v: View) : RecyclerView.ViewHolder(v)

    // posição no adaptador x posição em [cats]: o rótulo "Categorias" ocupa a posição 1 (se houver categorias)
    private val hasHeader get() = cats.size > 1
    private fun entryOf(p: Int) = if (hasHeader && p > 1) p - 1 else p
    private fun posOf(entry: Int) = if (hasHeader && entry >= 1) entry + 1 else entry

    override fun getItemCount() = cats.size + if (hasHeader) 1 else 0
    override fun getItemViewType(position: Int) = if (hasHeader && position == 1) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        if (viewType == 1) return HeaderVH(LayoutInflater.from(parent.context).inflate(R.layout.item_live_cat_header, parent, false))
        val h = VH(LayoutInflater.from(parent.context).inflate(R.layout.item_live_cat, parent, false))
        h.itemView.setOnClickListener {
            val p = h.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION) onClick(cats[entryOf(p)].index)
        }
        h.itemView.setOnLongClickListener {                       // segurar o OK: ocultar a categoria
            val p = h.bindingAdapterPosition
            val e = if (p != RecyclerView.NO_POSITION) cats[entryOf(p)] else null
            if (e != null && e.index > 0) { onLongClick(e.index); true } else false
        }
        h.itemView.setOnFocusChangeListener { _, focused ->
            val p = h.bindingAdapterPosition
            if (focused && p != RecyclerView.NO_POSITION) onFocus(cats[entryOf(p)].index)
        }
        return h
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val h = holder as? VH ?: return
        val c = cats[entryOf(position)]
        h.name.text = c.name
        h.count.text = c.count.toString()
        h.itemView.isActivated = c.index == selected
    }

    // atualização parcial: não recria a view, então o foco do controle não se perde
    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) onBindViewHolder(holder, position)
        else if (holder is VH) holder.itemView.isActivated = cats[entryOf(position)].index == selected
    }

    private var rv: RecyclerView? = null
    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) { rv = recyclerView }
    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) { if (rv === recyclerView) rv = null }

    fun setSelected(index: Int) {
        if (index == selected) return
        val old = cats.indexOfFirst { it.index == selected }
        selected = index
        val now = cats.indexOfFirst { it.index == index }
        // chamado quando o foco muda, às vezes no meio de um layout: adia para não derrubar o app
        val apply = {
            if (old >= 0) notifyItemChanged(posOf(old), "sel")
            if (now >= 0) notifyItemChanged(posOf(now), "sel")
        }
        val r = rv
        if (r != null && (r.isComputingLayout || r.isLayoutRequested)) r.post { apply() } else apply()
    }
}
