package com.xtreamtv.home

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.dispose
import com.xtreamtv.R

/**
 * Início: "Continuar assistindo" (fileira de cards horizontais) e, abaixo, as sugestões em grade de
 * [COLUMNS] colunas com cards 2:3. Tudo numa lista só, que rola junto (use com GridLayoutManager(COLUMNS)).
 */
class HomeGridAdapter(
    rows: List<HomeRow>,
    private val onFocus: (HomeItem) -> Unit,
    private val onClick: (HomeItem) -> Unit,
    private val columns: Int = COLUMNS,
    perSection: Int = PER_SECTION
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private sealed class Entry {
        class Title(val row: HomeRow) : Entry()
        class Strip(val row: HomeRow) : Entry()
        class Cell(val item: HomeItem) : Entry()
    }

    private val entries: List<Entry> = buildList {
        for (r in rows) {
            if (r.style == RowStyle.CARD) { add(Entry.Strip(r)); continue }
            add(Entry.Title(r))
            r.items.take(perSection).forEach { add(Entry.Cell(it)) }
        }
    }

    val spanLookup = object : GridLayoutManager.SpanSizeLookup() {
        override fun getSpanSize(position: Int) = if (entries[position] is Entry.Cell) 1 else columns
    }

    override fun getItemCount() = entries.size
    override fun getItemViewType(position: Int) = when (entries[position]) {
        is Entry.Title -> 0; is Entry.Strip -> 1; is Entry.Cell -> 2
    }

    private class TitleVH(v: View) : RecyclerView.ViewHolder(v) { val title: TextView = v.findViewById(R.id.rowTitle) }
    private class StripVH(v: View, val adapter: PosterAdapter) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.rowTitle)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        val d = parent.resources.displayMetrics.density
        return when (viewType) {
            0 -> {
                // só o título (a lista já tem 16dp de margem lateral)
                val v = inf.inflate(R.layout.item_row, parent, false)
                v.findViewById<View>(R.id.rowItems).visibility = View.GONE
                (v.findViewById<TextView>(R.id.rowTitle).layoutParams as ViewGroup.MarginLayoutParams).apply {
                    marginStart = (6 * d).toInt(); topMargin = (4 * d).toInt(); bottomMargin = (14 * d).toInt()
                }
                v.findViewById<TextView>(R.id.rowTitle).apply { setTextColor(Color.parseColor("#8E8E93")); textSize = 19f }
                TitleVH(v)
            }
            1 -> {
                val v = inf.inflate(R.layout.item_row, parent, false)
                val a = PosterAdapter(RowStyle.CARD, onFocus, onClick)
                val list = v.findViewById<RecyclerView>(R.id.rowItems)
                list.layoutManager = LinearLayoutManager(parent.context, RecyclerView.HORIZONTAL, false)
                list.adapter = a
                list.setPadding(0, list.paddingTop, 0, list.paddingBottom)   // a lista do Início já tem a margem
                (v.findViewById<TextView>(R.id.rowTitle).layoutParams as ViewGroup.MarginLayoutParams).marginStart = (6 * d).toInt()
                StripVH(v, a)
            }
            else -> {
                val h = PosterAdapter.VH(inf.inflate(R.layout.item_poster, parent, false))
                PosterAdapter.fitToSpan(h, parent, columns)
                PosterAdapter.setup(h, RowStyle.POSTER, parent, { (entries.getOrNull(it) as? Entry.Cell)?.item }, onFocus, onClick)
                h
            }
        }
    }

    private val highlight = Color.parseColor("#8E8E93")

    override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
        when (val e = entries[position]) {
            is Entry.Title -> (h as TitleVH).title.text = titleOf(e.row)
            is Entry.Strip -> (h as StripVH).apply { title.text = titleOf(e.row); adapter.submitList(e.row.items) }
            is Entry.Cell -> PosterAdapter.bind(h as PosterAdapter.VH, e.item)
        }
    }

    override fun onViewRecycled(h: RecyclerView.ViewHolder) {
        if (h is PosterAdapter.VH) { h.image.dispose(); h.itemView.animate().cancel() }
    }

    private fun titleOf(r: HomeRow): CharSequence {
        val sb = android.text.SpannableStringBuilder(r.title)
        if (r.highlight.isNotEmpty()) {
            val start = sb.length + 1
            sb.append(' ').append(r.highlight)
            sb.setSpan(android.text.style.ForegroundColorSpan(highlight), start, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    companion object {
        const val COLUMNS = 5
        private const val PER_SECTION = 10      // 2 linhas de 5 por seção
    }
}
