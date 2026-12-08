package com.xtreamtv.home

import android.animation.ValueAnimator
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.xtreamtv.R

/**
 * Pôsteres/cards. Usa ListAdapter + DiffUtil: ao trocar a lista só os itens que mudaram são
 * redesenhados. Listeners são criados uma vez por ViewHolder (e não a cada bind).
 */
class PosterAdapter(
    private val style: RowStyle,
    private val onFocus: (HomeItem) -> Unit,
    private val onClick: (HomeItem) -> Unit,
    /** Busca a sinopse do item (ver [Synopsis]); null = o card aberto mostra só o que o item já traz. */
    private val synopsis: ((HomeItem, (meta: String, plot: String) -> Unit) -> Unit)? = null
) : ListAdapter<HomeItem, PosterAdapter.VH>(DIFF) {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val frame: View = v.findViewById(R.id.frame)
        val image: ImageView = v.findViewById(R.id.image)
        val imageTitle: TextView = v.findViewById(R.id.imageTitle)
        val caption: TextView = v.findViewById(R.id.caption)
        val badge: TextView? = v.findViewById(R.id.badge)
        val progress: ProgressBar? = v.findViewById(R.id.progress)
        // só o pôster tem painel de sinopse (o card "continuar assistindo" não)
        val posterBox: View? = v.findViewById(R.id.posterBox)
        val info: View? = v.findViewById(R.id.info)
        val infoTitle: TextView? = v.findViewById(R.id.infoTitle)
        val infoMeta: TextView? = v.findViewById(R.id.infoMeta)
        val infoDesc: TextView? = v.findViewById(R.id.infoDesc)
        var baseW = 0
        var anim: ValueAnimator? = null
        var expanded = false
        var pending: Runnable? = null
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
            if (p != RecyclerView.NO_POSITION) onClick(getItem(p))
        }
        h.baseW = h.frame.layoutParams.width
        if (h.info != null) h.frame.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> v.invalidateOutline() }
        h.frame.setOnFocusChangeListener { _, focused ->
            h.caption.setTextColor(if (focused) COLOR_FOCUSED else COLOR_MUTED)
            if (h.info != null) {
                // pôster: em vez de aumentar, o card abre na horizontal com a sinopse
                if (focused) expand(h) else collapse(h, animate = true)
            } else {
                val s = if (focused) 1.18f else 1f
                h.itemView.animate().scaleX(s).scaleY(s).setDuration(120).start()
            }
            // mantém o item em foco por cima dos vizinhos
            h.itemView.translationZ = if (focused) 8f else 0f
            if (focused) {
                val p = h.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) onFocus(getItem(p))
            }
        }
        return h
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val item = getItem(position)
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

        h.badge?.visibility = if (item.isSeries) View.VISIBLE else View.GONE
        h.progress?.let {
            it.visibility = if (item.progress >= 0) View.VISIBLE else View.GONE
            it.progress = item.progress.coerceIn(0, 100)
        }

        // o item pode ser reaproveitado já com foco/escala de outra posição
        if (!h.frame.hasFocus()) {
            h.itemView.scaleX = 1f; h.itemView.scaleY = 1f; h.itemView.translationZ = 0f
            h.caption.setTextColor(COLOR_MUTED)
            if (h.info != null) collapse(h, animate = false)
        } else if (h.info != null) bindInfo(h, item, "", null)    // lista atualizada com o card aberto: refaz o texto
    }

    // ---------- card que abre na horizontal ----------

    /** Texto do painel: título, linha de informações e sinopse (ou o que ainda falta). */
    private fun bindInfo(h: VH, item: HomeItem, meta: String, plot: String?) {
        h.infoTitle?.text = item.title
        h.infoMeta?.text = meta.ifBlank { item.subtitle }
        h.infoDesc?.text = when {
            !plot.isNullOrBlank() -> plot
            item.description.isNotBlank() && !item.description.startsWith("Nota ") -> item.description
            plot == null && synopsis != null -> "Carregando sinopse…"
            else -> item.description.ifBlank { "Sem sinopse disponível." }
        }
    }

    private fun expand(h: VH) {
        val item = h.bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION }?.let { getItem(it) } ?: return
        val d = h.frame.resources.displayMetrics.density
        val targetW = h.baseW + (EXTRA_DP * d).toInt()
        // sem espaço à direita (borda da tela)? abre para a esquerda: o pôster vai para o lado direito
        val loc = IntArray(2).also { h.frame.getLocationOnScreen(it) }
        val screenW = h.frame.resources.displayMetrics.widthPixels
        val left = loc[0] + targetW > screenW - (16 * d)
        val poster = h.posterBox!!
        val info = h.info!!
        (poster.layoutParams as FrameLayout.LayoutParams).gravity = if (left) Gravity.END else Gravity.START
        (info.layoutParams as FrameLayout.LayoutParams).apply {
            marginStart = if (left) 0 else h.baseW
            marginEnd = if (left) h.baseW else 0
        }
        poster.requestLayout()

        h.expanded = true
        bindInfo(h, item, "", if (item.description.isNotBlank() && !item.description.startsWith("Nota ")) item.description else null)
        info.alpha = 0f
        info.visibility = View.VISIBLE
        h.anim?.cancel()
        val startW = h.frame.layoutParams.width
        h.anim = ValueAnimator.ofInt(startW, targetW).apply {
            duration = 160
            addUpdateListener {
                val w = it.animatedValue as Int
                h.frame.layoutParams.width = w
                h.frame.translationX = if (left) -(w - h.baseW).toFloat() else 0f
                info.alpha = (w - h.baseW).toFloat() / (targetW - h.baseW)
                h.frame.requestLayout()
            }
            start()
        }

        // sinopse: espera o foco assentar (passagem rápida pelos cards não dispara rede)
        h.pending?.let { h.frame.removeCallbacks(it) }
        val load = synopsis
        if (load != null) {
            val r = Runnable {
                load(item) { meta, plot ->
                    // o card pode ter sido reaproveitado ou ter perdido o foco enquanto a resposta vinha
                    val pos = h.bindingAdapterPosition
                    if (h.expanded && pos != RecyclerView.NO_POSITION && getItem(pos).id == item.id) bindInfo(h, item, meta, plot)
                }
            }
            h.pending = r
            h.frame.postDelayed(r, SYNOPSIS_DELAY_MS)
        }
    }

    private fun collapse(h: VH, animate: Boolean) {
        h.pending?.let { h.frame.removeCallbacks(it) }
        h.pending = null
        h.anim?.cancel()
        h.expanded = false
        val info = h.info ?: return
        val startW = h.frame.layoutParams.width
        val fromLeft = h.frame.translationX < 0f
        if (!animate || startW <= h.baseW) {
            h.frame.layoutParams.width = h.baseW
            h.frame.translationX = 0f
            info.visibility = View.GONE
            h.frame.requestLayout()
            return
        }
        h.anim = ValueAnimator.ofInt(startW, h.baseW).apply {
            duration = 120
            addUpdateListener {
                val w = it.animatedValue as Int
                h.frame.layoutParams.width = w
                h.frame.translationX = if (fromLeft) -(w - h.baseW).toFloat() else 0f
                info.alpha = (w - h.baseW).toFloat() / (startW - h.baseW)
                h.frame.requestLayout()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (!h.expanded) { info.visibility = View.GONE; h.frame.translationX = 0f }
                }
            })
            start()
        }
    }

    override fun onViewRecycled(h: VH) {
        h.image.dispose()                        // cancela carregamento de imagem fora da tela
        h.itemView.animate().cancel()
        if (h.info != null) collapse(h, animate = false)
    }

    private companion object {
        const val ROUND_DP = 14f
        const val EXTRA_DP = 236            // quanto o card cresce na horizontal ao abrir
        const val SYNOPSIS_DELAY_MS = 350L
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
