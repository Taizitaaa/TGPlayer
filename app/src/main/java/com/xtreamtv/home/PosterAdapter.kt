package com.xtreamtv.home

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.xtreamtv.R

class PosterAdapter(
    private val style: RowStyle,
    private val items: List<HomeItem>,
    private val onFocus: (HomeItem) -> Unit,
    private val onClick: (HomeItem) -> Unit
) : RecyclerView.Adapter<PosterAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val frame: View = v.findViewById(R.id.frame)
        val image: ImageView = v.findViewById(R.id.image)
        val imageTitle: TextView = v.findViewById(R.id.imageTitle)
        val play: View = v.findViewById(R.id.play)
        val caption: TextView = v.findViewById(R.id.caption)
        val badge: TextView? = v.findViewById(R.id.badge)
        val progress: ProgressBar? = v.findViewById(R.id.progress)
    }

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val layout = if (style == RowStyle.CARD) R.layout.item_card else R.layout.item_poster
        return VH(LayoutInflater.from(parent.context).inflate(layout, parent, false))
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val item = items[position]
        h.caption.text = item.title

        if (item.imageUrl.isNullOrBlank()) {
            // sem imagem: mostra o título sobre o fundo gradiente
            h.image.setImageResource(R.drawable.bg_placeholder)
            h.imageTitle.text = item.title
            h.imageTitle.visibility = View.VISIBLE
        } else {
            h.imageTitle.visibility = View.GONE
            h.image.load(item.imageUrl) {
                crossfade(true)
                placeholder(R.drawable.bg_placeholder)
                error(R.drawable.bg_placeholder)
            }
        }

        h.badge?.visibility = if (item.isSeries) View.VISIBLE else View.GONE
        h.progress?.let {
            it.visibility = if (item.progress >= 0) View.VISIBLE else View.GONE
            it.progress = item.progress.coerceIn(0, 100)
        }

        h.frame.setOnClickListener { onClick(item) }
        h.frame.setOnFocusChangeListener { _, focused ->
            h.play.visibility = if (focused) View.VISIBLE else View.GONE
            h.caption.setTextColor(if (focused) 0xFFFFFFFF.toInt() else 0xFF9AA7B6.toInt())
            val s = if (focused) 1.18f else 1f
            h.itemView.animate().scaleX(s).scaleY(s).setDuration(160).start()
            // mantém o item em foco por cima dos vizinhos
            h.itemView.translationZ = if (focused) 8f else 0f
            if (focused) onFocus(item)
        }
    }
}
