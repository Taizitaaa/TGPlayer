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
 * Grade de programação da aba Canais: cada linha tem número, logo e nome do canal e, ao lado, os programas
 * em blocos proporcionais ao horário ([timeline]). A programação de cada canal é buscada só quando a linha
 * aparece ([onNeedSchedule]).
 */
class LiveChannelAdapter(
    private val items: List<HomeItem>,
    private val timeline: EpgTimeline,
    private val onNeedSchedule: (position: Int) -> Unit,
    private val onClick: (position: Int) -> Unit,
    private val onLongClick: (position: Int) -> Unit = {}
) : RecyclerView.Adapter<LiveChannelAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val number: TextView = v.findViewById(R.id.chNumber)
        val logo: ImageView = v.findViewById(R.id.chLogo)
        val name: TextView = v.findViewById(R.id.chName)
        val grid: EpgRowView = v.findViewById(R.id.chGrid)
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

    private val schedules = HashMap<Int, List<Programme>>()
    private val requested = HashSet<Int>()

    fun scheduleOf(position: Int): List<Programme>? = schedules[position]
    fun nowOf(position: Int): EpgNow? = schedules[position]?.let { EpgNow.from(it) }

    /** A busca não terminou a tempo: a próxima vez que a linha for mostrada, busca de novo. */
    fun allowRetry(position: Int): Boolean {
        val n = (attempts[position] ?: 0) + 1
        attempts[position] = n
        if (n > 3) { schedules[position] = emptyList(); safeNotify(position); return false }   // desiste: "Sem informações"
        requested.remove(position)
        return true
    }

    /** Remonta a linha (se estiver visível, ela pede a programação de novo). */
    fun refreshRow(position: Int) = safeNotify(position)

    private val attempts = HashMap<Int, Int>()

    fun setSchedule(position: Int, list: List<Programme>) {
        schedules[position] = list
        safeNotify(position)
    }

    /** O relógio andou: redesenha as linhas visíveis (régua, linha do "agora" e blocos). */
    fun refreshTime() {
        val r = rv ?: return
        for (i in 0 until r.childCount) (r.getChildAt(i).findViewById<View>(R.id.chGrid))?.invalidate()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val h = VH(LayoutInflater.from(parent.context).inflate(R.layout.item_live_channel, parent, false))
        h.grid.timeline = timeline
        h.itemView.setOnClickListener {
            val p = h.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION) onClick(p)
        }
        h.itemView.setOnLongClickListener {
            val p = h.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION) { onLongClick(p); true } else false
        }
        h.itemView.setOnFocusChangeListener { _, focused ->
            h.grid.highlight = focused
        }
        return h
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val item = items[position]
        h.number.text = (position + 1).toString()
        h.name.text = item.title
        h.itemView.isActivated = position == selected
        h.grid.highlight = h.itemView.isFocused
        if (item.imageUrl.isNullOrBlank()) { h.logo.dispose(); h.logo.setImageDrawable(null) }
        else h.logo.load(item.imageUrl) { crossfade(false) }

        h.grid.programmes = schedules[position]
        if (!schedules.containsKey(position) && requested.add(position)) h.itemView.post { onNeedSchedule(position) }
    }

    override fun getItemCount() = items.size
}
