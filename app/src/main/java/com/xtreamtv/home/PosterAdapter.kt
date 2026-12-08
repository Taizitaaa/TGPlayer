package com.xtreamtv.home

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil3.dispose
import coil3.load
import coil3.request.crossfade
import coil3.request.placeholder
import coil3.request.error
import com.xtreamtv.R

/**
 * Pôsteres/cards (sem sinopse: ela aparece no painel grande do topo). Usa ListAdapter + DiffUtil: ao trocar a lista só os itens que mudaram são
 * redesenhados. Listeners são criados uma vez por ViewHolder (e não a cada bind).
 */
class PosterAdapter(
    private val style: RowStyle,
    private val onFocus: (HomeItem) -> Unit,
    private val onClick: (HomeItem) -> Unit
) : ListAdapter<HomeItem, PosterAdapter.VH>(DIFF) {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val frame: View = v.findViewById(R.id.frame)
        val image: ImageView = v.findViewById(R.id.image)
        val imageTitle: TextView = v.findViewById(R.id.imageTitle)
        val caption: TextView = v.findViewById(R.id.caption)
        val progress: ProgressBar? = v.findViewById(R.id.progress)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val layout = if (style == RowStyle.CARD) R.layout.item_card else R.layout.item_poster
        val h = VH(LayoutInflater.from(parent.context).inflate(layout, parent, false))
        // recorte arredondado garantido (imagem, placeholder e borda de foco seguem o mesmo contorno)
        val radius = ROUND_DP * parent.resources.displayMetrics.density
        h.frame.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        h.frame.clipToOutline = true
        h.frame.setOnClickListener {
            val p = h.bindingAdapterPosition
            itemAtOrNull(p)?.let(onClick)
        }
        h.frame.setOnFocusChangeListener { _, focused ->
            h.caption.setTextColor(if (focused) COLOR_FOCUSED else COLOR_MUTED)
            val s = if (focused) (if (style == RowStyle.CARD) 1.18f else 1.1f) else 1f
            h.itemView.animate().scaleX(s).scaleY(s).setDuration(120).start()
            // mantém o item em foco por cima dos vizinhos
            h.itemView.translationZ = if (focused) 8f else 0f
            if (focused) itemAtOrNull(h.bindingAdapterPosition)?.let(onFocus)
        }
        return h
    }

    /** Posição do holder pode estar defasada em relação à lista (submitList em andamento): nunca estoura. */
    private fun itemAtOrNull(pos: Int): HomeItem? =
        if (pos == RecyclerView.NO_POSITION) null else currentList.getOrNull(pos)

    override fun onBindViewHolder(h: VH, position: Int) {
        val item = itemAtOrNull(position) ?: return
        h.caption.text = item.title

        if (item.imageUrl.isNullOrBlank()) {
            // sem imagem: mostra o título sobre o fundo gradiente
            h.image.dispose()
            h.image.setImageResource(R.drawable.bg_placeholder)
            h.imageTitle.text = item.title
            h.imageTitle.visibility = View.VISIBLE
        } else {
            h.imageTitle.visibility = View.GONE
            h.image.load(item.imageUrl) {
                crossfade(false)                 // crossfade em cada bind pesa na rolagem
                placeholder(R.drawable.bg_placeholder)
                error(R.drawable.bg_placeholder)
            }
        }

        h.progress?.let {
            it.visibility = if (item.progress >= 0) View.VISIBLE else View.GONE
            it.progress = item.progress.coerceIn(0, 100)
        }

        // o item pode ser reaproveitado já com foco/escala de outra posição
        if (!h.frame.hasFocus()) {
            h.itemView.scaleX = 1f; h.itemView.scaleY = 1f; h.itemView.translationZ = 0f
            h.caption.setTextColor(COLOR_MUTED)
        }
    }

    override fun onViewRecycled(h: VH) {
        h.image.dispose()                        // cancela carregamento de imagem fora da tela
        h.itemView.animate().cancel()
    }

    private companion object {
        const val ROUND_DP = 14f
        const val COLOR_FOCUSED = 0xFFFFFFFF.toInt()
        const val COLOR_MUTED = 0xFFB3B3B3.toInt()

        // compara só o que aparece na tela (comparar o payload inteiro seria caro)
        val DIFF = object : DiffUtil.ItemCallback<HomeItem>() {
            override fun areItemsTheSame(a: HomeItem, b: HomeItem) = a.id == b.id
            override fun areContentsTheSame(a: HomeItem, b: HomeItem) =
                a.title == b.title && a.imageUrl == b.imageUrl && a.progress == b.progress &&
                    a.isSeries == b.isSeries && a.subtitle == b.subtitle
        }
    }
}
