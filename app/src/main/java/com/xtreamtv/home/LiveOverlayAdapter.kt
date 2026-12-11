package com.xtreamtv.home

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil3.dispose
import coil3.load
import coil3.request.crossfade
import com.xtreamtv.R

/**
 * Lista de canais da tela Ao Vivo: logo, "N. Nome", programa de agora e barra de andamento.
 * O programa de cada canal é buscado só quando a linha aparece ([onNeedNow]).
 */
class LiveOverlayAdapter(
    private val items: List<HomeItem>,
    private val onNeedNow: (position: Int) -> Unit,
    private val onClick: (position: Int) -> Unit,
    private val onLongClick: (position: Int) -> Unit = {}
) : RecyclerView.Adapter<LiveOverlayAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val logo: ImageView = v.findViewById(R.id.chLogo)
        val name: TextView = v.findViewById(R.id.chName)
        val program: TextView = v.findViewById(R.id.chProgram)
        val progress: ProgressBar = v.findViewById(R.id.chProgress)
    }

    private var rv: RecyclerView? = null

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) { rv = recyclerView }
    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) { if (rv === recyclerView) rv = null }

    /** notifyItemChanged durante layout/scroll derruba o app (IllegalStateException): adia se preciso. */
    private fun safeNotify(position: Int) {
        if (position < 0 || position >= items.size) return
        val r = rv
        if (r != null && r.isComputingLayout) {
            r.post { if (position < items.size) notifyItemChanged(position) }
        } else notifyItemChanged(position)
    }

    var selected = -1
        set(v) {
            val old = field; field = v
            if (old >= 0) safeNotify(old)
            if (v >= 0) safeNotify(v)
        }

    private val now = HashMap<Int, EpgNow?>()
    private val requested = HashSet<Int>()

    fun nowOf(position: Int): EpgNow? = now[position]

    fun setNow(position: Int, e: EpgNow?) {
        now[position] = e
        safeNotify(position)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val h = VH(LayoutInflater.from(parent.context).inflate(R.layout.item_live_overlay_channel, parent, false))
        h.itemView.setOnClickListener {
            val p = h.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION) onClick(p)
        }
        h.itemView.setOnLongClickListener {
            val p = h.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION) { onLongClick(p); true } else false
        }
        return h
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val item = items[position]
        h.name.text = "${position + 1}. ${item.title}"
        h.itemView.isActivated = position == selected
        if (item.imageUrl.isNullOrBlank()) { h.logo.dispose(); h.logo.setImageDrawable(null) }
        else h.logo.load(item.imageUrl) { crossfade(false) }

        val e = now[position]
        val cur = e?.now
        h.program.text = cur?.title ?: item.subtitle
        if (cur != null && cur.stopMs > cur.startMs) {
            val pct = ((System.currentTimeMillis() - cur.startMs) * 100 / (cur.stopMs - cur.startMs)).toInt()
            h.progress.progress = pct.coerceIn(0, 100)
            h.progress.visibility = View.VISIBLE
        } else h.progress.visibility = View.INVISIBLE

        if (!now.containsKey(position) && requested.add(position)) h.itemView.post { onNeedNow(position) }
    }

    override fun getItemCount() = items.size
}
