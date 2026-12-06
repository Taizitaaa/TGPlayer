package com.xtreamtv.home

import android.graphics.Color
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.graphics.Typeface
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
    private val onClick: (HomeItem) -> Unit
) : RecyclerView.Adapter<RowsAdapter.VH>() {

    private val pool = RecyclerView.RecycledViewPool()

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.rowTitle)
        val list: RecyclerView = v.findViewById(R.id.rowItems)
    }

    override fun getItemCount() = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_row, parent, false)
        val vh = VH(v)
        vh.list.layoutManager = LinearLayoutManager(parent.context, RecyclerView.HORIZONTAL, false)
        vh.list.setRecycledViewPool(pool)
        vh.list.setHasFixedSize(true)
        return vh
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val row = rows[position]
        val sb = SpannableStringBuilder(row.title)
        if (row.highlight.isNotEmpty()) {
            val start = sb.length + 1
            sb.append(' ').append(row.highlight)
            sb.setSpan(ForegroundColorSpan(Color.parseColor("#C3CCD6")), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(StyleSpan(Typeface.NORMAL), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        h.title.text = sb
        h.list.adapter = PosterAdapter(row.style, row.items, onFocus, onClick)
    }
}
