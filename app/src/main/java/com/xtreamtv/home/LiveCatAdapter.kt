package com.xtreamtv.home

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil3.dispose
import coil3.load
import coil3.request.crossfade
import com.xtreamtv.R

/**
 * Faixa de categorias da aba Canais (desliza para os lados). Cada chip mostra mini logos de
 * canais da categoria, o nome e a quantidade. [onFocus] dispara ao passar o foco (deslizar);
 * [onClick] ao confirmar (OK/toque).
 */
class LiveCatAdapter(
    private val cats: List<Entry>,
    private var selected: Int,
    private val onFocus: (Int) -> Unit,
    private val onClick: (Int) -> Unit,
    private val onLongClick: (Int) -> Unit = {}
) : RecyclerView.Adapter<LiveCatAdapter.VH>() {

    /** [index] 0 = todos os canais; n = categoria n. [logos] = até 3 logos de canais dela. */
    data class Entry(val index: Int, val name: String, val count: Int, val logos: List<String> = emptyList())

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val logos: List<ImageView> = listOf(R.id.logo0, R.id.logo1, R.id.logo2).map { v.findViewById(it) }
        val name: TextView = v.findViewById(R.id.catName)
        val count: TextView = v.findViewById(R.id.catCount)
    }

    override fun getItemCount() = cats.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val h = VH(LayoutInflater.from(parent.context).inflate(R.layout.item_live_cat, parent, false))
        h.itemView.setOnClickListener {
            val p = h.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION) onClick(cats[p].index)
        }
        h.itemView.setOnLongClickListener {                       // segurar o OK: ocultar a categoria
            val p = h.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION && cats[p].index > 0) { onLongClick(cats[p].index); true } else false
        }
        h.itemView.setOnFocusChangeListener { _, focused ->
            val p = h.bindingAdapterPosition
            if (focused && p != RecyclerView.NO_POSITION) onFocus(cats[p].index)
        }
        return h
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val c = cats[position]
        h.name.text = c.name
        h.count.text = c.count.toString()
        h.itemView.isActivated = c.index == selected
        h.logos.forEachIndexed { i, iv ->
            val url = c.logos.getOrNull(i)
            if (url == null) { iv.dispose(); iv.visibility = View.GONE }
            else { iv.visibility = View.VISIBLE; iv.load(url) { crossfade(false) } }
        }
    }

    // atualização parcial: não recria a view, então o foco do controle não se perde
    override fun onBindViewHolder(h: VH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) onBindViewHolder(h, position)
        else h.itemView.isActivated = cats[position].index == selected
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
            if (old >= 0) notifyItemChanged(old, "sel")
            if (now >= 0) notifyItemChanged(now, "sel")
        }
        val r = rv
        if (r != null && (r.isComputingLayout || r.isLayoutRequested)) r.post { apply() } else apply()
    }
}
