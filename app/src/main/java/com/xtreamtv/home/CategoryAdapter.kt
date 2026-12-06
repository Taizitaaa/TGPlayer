package com.xtreamtv.home

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.xtreamtv.R

/**
 * Lista vertical de categorias (nome + quantidade), no lado esquerdo.
 * [onSelect] dispara quando o item recebe o foco; [onClick] quando é confirmado (OK/toque).
 */
class CategoryAdapter(
    private val cats: List<Pair<String, Int>>,
    private var selected: Int,
    private val onSelect: (Int) -> Unit,
    private val onClick: (Int) -> Unit
) : RecyclerView.Adapter<CategoryAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val name: TextView = v.findViewById(R.id.catName)
        val count: TextView = v.findViewById(R.id.catCount)
    }

    override fun getItemCount() = cats.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_category, parent, false))

    override fun onBindViewHolder(h: VH, position: Int) {
        h.name.text = cats[position].first
        h.count.text = cats[position].second.toString()
        h.itemView.isActivated = position == selected
        h.itemView.setOnClickListener { onClick(h.bindingAdapterPosition) }
        h.itemView.setOnFocusChangeListener { _, focused ->
            if (focused) onSelect(h.bindingAdapterPosition)
        }
    }

    // atualização parcial: não recria a view, então o foco do controle não se perde
    override fun onBindViewHolder(h: VH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) onBindViewHolder(h, position)
        else h.itemView.isActivated = position == selected
    }

    fun setSelected(i: Int) {
        val old = selected
        selected = i
        if (old in cats.indices) notifyItemChanged(old, "sel")
        if (i in cats.indices) notifyItemChanged(i, "sel")
    }
}
