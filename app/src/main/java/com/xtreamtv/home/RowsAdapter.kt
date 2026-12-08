package com.xtreamtv.home

import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.xtreamtv.R

/** Lista vertical de fileiras; cada fileira é um RecyclerView horizontal de pôsteres/cards. */
class RowsAdapter(
    private val rows: List<HomeRow>,
    private val onFocus: (HomeItem) -> Unit,
    private val onClick: (HomeItem) -> Unit,
    private val synopsis: ((HomeItem, (String, String) -> Unit) -> Unit)? = null
) : RecyclerView.Adapter<RowsAdapter.VH>() {

    // pool compartilhado entre todas as fileiras: views de pôster são reaproveitadas entre elas
    private val pool = RecyclerView.RecycledViewPool().apply { setMaxRecycledViews(0, 30) }

    private val highlightColor = Color.parseColor("#B3B3B3")

    class VH(v: View, val adapter: PosterAdapter) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.rowTitle)
        val list: RecyclerView = v.findViewById(R.id.rowItems)
    }

    override fun getItemCount() = rows.size

    // um tipo por estilo: assim cada ViewHolder mantém sempre o mesmo PosterAdapter
    override fun getItemViewType(position: Int) = rows[position].style.ordinal

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_row, parent, false)
        val adapter = PosterAdapter(RowStyle.values()[viewType], onFocus, onClick, synopsis)
        val vh = VH(v, adapter)
        vh.list.layoutManager = LinearLayoutManager(parent.context, RecyclerView.HORIZONTAL, false).apply {
            initialPrefetchItemCount = 6          // pré-carrega itens da fileira antes de ela aparecer
        }
        vh.list.setRecycledViewPool(pool)
        // sem setHasFixedSize(true): o RecyclerView usa wrap_content (lint InvalidSetHasFixedSize)
        vh.list.setItemViewCacheSize(4)
        vh.list.adapter = adapter
        return vh
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val row = rows[position]
        val sb = SpannableStringBuilder(row.title)
        if (row.highlight.isNotEmpty()) {
            val start = sb.length + 1
            sb.append(' ').append(row.highlight)
            sb.setSpan(ForegroundColorSpan(highlightColor), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(StyleSpan(Typeface.NORMAL), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        h.title.text = sb
        h.adapter.submitList(row.items)
    }
}
