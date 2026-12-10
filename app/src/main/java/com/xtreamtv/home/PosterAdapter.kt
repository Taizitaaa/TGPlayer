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
    private val onClick: (HomeItem) -> Unit,
    private val spanCount: Int = 0          // > 0: card 2:3 que preenche a coluna (grade de N colunas)
) : ListAdapter<HomeItem, PosterAdapter.VH>(DIFF) {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val frame: View = v.findViewById(R.id.frame)
        val clip: View = v.findViewById(R.id.clip)            // miniatura recortada (o anel de foco fica em volta, no frame)
        val image: ImageView = v.findViewById(R.id.image)
        val imageTitle: TextView = v.findViewById(R.id.imageTitle)
        val caption: TextView = v.findViewById(R.id.caption)
        val meta: TextView? = v.findViewById(R.id.meta)          // só no pôster: ano (ou nota) embaixo do título
        val progress: ProgressBar? = v.findViewById(R.id.progress)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val layout = if (style == RowStyle.CARD) R.layout.item_card else R.layout.item_poster
        val h = VH(LayoutInflater.from(parent.context).inflate(layout, parent, false))
        if (spanCount > 0 && style == RowStyle.POSTER) fitToSpan(h, parent, spanCount)
        setup(h, style, parent, { itemAtOrNull(it) }, onFocus, onClick)
        return h
    }

    /** Posição do holder pode estar defasada em relação à lista (submitList em andamento): nunca estoura. */
    private fun itemAtOrNull(pos: Int): HomeItem? =
        if (pos == RecyclerView.NO_POSITION) null else currentList.getOrNull(pos)

    override fun onBindViewHolder(h: VH, position: Int) {
        val item = itemAtOrNull(position) ?: return
        bind(h, item)
    }

    override fun onViewRecycled(h: VH) {
        h.image.dispose()                        // cancela carregamento de imagem fora da tela
        h.itemView.animate().cancel()
        h.clip.animate().cancel()
    }

    companion object {
        private const val ROUND_DP = 14f
        private const val REST_ELEVATION_DP = 3f       // sombra suave em repouso
        private const val FOCUS_LIFT_DP = 9f           // com foco a sombra fica maior (card "sobe")
        private const val COLOR_FOCUSED = 0xFFFFFFFF.toInt()
        private const val COLOR_MUTED = 0xFFB3B3B3.toInt()

        /** Card 2:3 que ocupa a coluna inteira (largura da coluna menos o espaço entre cards). */
        fun fitToSpan(h: VH, parent: ViewGroup, spanCount: Int) {
            val d = parent.resources.displayMetrics.density
            val inner = (parent.width - parent.paddingStart - parent.paddingEnd)
                .takeIf { it > 0 } ?: parent.resources.displayMetrics.widthPixels
            val col = inner / spanCount
            val gap = (6 * d).toInt()                       // 6dp de cada lado = 12dp entre cards
            val w = col - 2 * gap
            val ring = 2 * h.frame.paddingLeft               // espaço do anel de foco em volta da miniatura
            h.itemView.layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (18 * d).toInt() }
            h.itemView.setPadding(gap, 0, gap, 0)
            (h.frame.layoutParams as ViewGroup.MarginLayoutParams).apply {
                width = ViewGroup.LayoutParams.MATCH_PARENT
                height = (w - ring) * 3 / 2 + ring          // miniatura em 2:3 (o anel fica fora dela)
            }
            (h.itemView as? ViewGroup)?.clipChildren = false
        }

        /** Recorte arredondado, clique e foco (escala + legenda). Criado uma vez por ViewHolder. */
        fun setup(
            h: VH, style: RowStyle, parent: ViewGroup, itemAt: (Int) -> HomeItem?,
            onFocus: (HomeItem) -> Unit, onClick: (HomeItem) -> Unit
        ) {
            val d = parent.resources.displayMetrics.density
            val radius = ROUND_DP * d
            // a miniatura é recortada pelo próprio contorno e projeta uma sombra suave (como na Apple TV);
            // o anel de foco (bg_poster_ring) é desenhado pelo frame, do lado de fora, sem cobrir a imagem
            h.clip.outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
            h.clip.clipToOutline = true
            h.clip.elevation = REST_ELEVATION_DP * d
            h.frame.setOnClickListener { itemAt(h.bindingAdapterPosition)?.let(onClick) }
            h.frame.setOnFocusChangeListener { _, focused ->
                if (h.meta == null) h.caption.setTextColor(if (focused) COLOR_FOCUSED else COLOR_MUTED)
                val sc = if (focused) (if (style == RowStyle.CARD) 1.18f else 1.1f) else 1f
                h.itemView.animate().scaleX(sc).scaleY(sc).setDuration(120).start()
                h.itemView.translationZ = if (focused) 8f else 0f
                h.clip.animate().translationZ(if (focused) FOCUS_LIFT_DP * d else 0f).setDuration(120).start()
                if (focused) itemAt(h.bindingAdapterPosition)?.let(onFocus)
            }
        }

        fun bind(h: VH, item: HomeItem) {
            val meta = h.meta
            if (meta != null) {
                // pôster: título limpo ("(2025)", "[4K]" saem) e o ano embaixo; sem ano na lista, mostra a nota
                val (clean, year) = Tmdb.clean(item.title)
                h.caption.text = clean
                meta.text = year.ifBlank { item.description.takeIf { it.startsWith("Nota ") }?.let { "★ " + it.removePrefix("Nota ") }.orEmpty() }
            } else h.caption.text = item.title
            if (item.imageUrl.isNullOrBlank()) {
                h.image.dispose()
                h.image.setImageResource(R.drawable.bg_placeholder)
                h.imageTitle.text = item.title
                h.imageTitle.visibility = View.VISIBLE
            } else {
                h.imageTitle.visibility = View.GONE
                h.image.load(item.imageUrl) {
                    crossfade(false)
                    placeholder(R.drawable.bg_placeholder)
                    error(R.drawable.bg_placeholder)
                }
            }
            h.progress?.let {
                it.visibility = if (item.progress >= 0) View.VISIBLE else View.GONE
                it.progress = item.progress.coerceIn(0, 100)
            }
            if (!h.frame.hasFocus()) {
                h.itemView.scaleX = 1f; h.itemView.scaleY = 1f; h.itemView.translationZ = 0f; h.clip.translationZ = 0f
                if (meta == null) h.caption.setTextColor(COLOR_MUTED)
            }
        }


        // compara só o que aparece na tela (comparar o payload inteiro seria caro)
        private val DIFF = object : DiffUtil.ItemCallback<HomeItem>() {
            override fun areItemsTheSame(a: HomeItem, b: HomeItem) = a.id == b.id
            override fun areContentsTheSame(a: HomeItem, b: HomeItem) =
                a.title == b.title && a.imageUrl == b.imageUrl && a.progress == b.progress &&
                    a.isSeries == b.isSeries && a.subtitle == b.subtitle
        }
    }
}
