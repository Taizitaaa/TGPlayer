package com.xtreamtv.home

import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import coil3.dispose
import coil3.load
import coil3.transform.CircleCropTransformation
import coil3.request.crossfade
import coil3.request.placeholder
import coil3.request.error
import coil3.request.transformations
import com.xtreamtv.R

/**
 * Fileira de elenco: foto redonda + nome. Sem foto (lista sem TMDB) mostra o ícone de perfil.
 * Reaproveita as mesmas views a cada troca de item (sem criar objetos novos na rolagem).
 */
class CastStrip(
    private val box: LinearLayout, private val max: Int = 7,
    faceDp: Int = 44, slotDp: Int = 64, private val textSp: Float = 9f
) {
    private val d = box.resources.displayMetrics.density
    private val faceSize = (faceDp * d).toInt()
    private val slotW = (slotDp * d).toInt()

    private class Slot(val root: LinearLayout, val face: ImageView, val name: TextView)
    private val slots = ArrayList<Slot>()

    private fun slot(i: Int): Slot {
        while (slots.size <= i) {
            val face = ImageView(box.context).apply {
                layoutParams = LinearLayout.LayoutParams(faceSize, faceSize)
                scaleType = ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val name = TextView(box.context).apply {
                layoutParams = LinearLayout.LayoutParams(slotW, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (3 * d).toInt() }
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(0xFFD0D0D0.toInt())
                textSize = textSp
                setShadowLayer(3f, 0f, 1f, 0xFF000000.toInt())
                setPadding((2 * d).toInt(), 0, (2 * d).toInt(), 0)
            }
            val root = LinearLayout(box.context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(slotW, LinearLayout.LayoutParams.WRAP_CONTENT)
                addView(face); addView(name)
            }
            slots.add(Slot(root, face, name))
        }
        return slots[i]
    }

    /** [members] vazio esconde a fileira. [enabled] = opção "Mostrar elenco" das configurações. */
    fun bind(members: List<CastMember>, enabled: Boolean) {
        val list = if (enabled) members.take(max) else emptyList()
        if (list.isEmpty()) { box.visibility = View.GONE; return }
        box.visibility = View.VISIBLE
        box.removeAllViews()
        list.forEachIndexed { i, m ->
            val s = slot(i)
            s.name.text = m.name
            if (m.photo.isBlank()) {
                s.face.dispose()
                s.face.load(R.drawable.ic_avatar) { transformations(CircleCropTransformation()) }
            } else {
                s.face.load(m.photo) {
                    crossfade(false)
                    placeholder(R.drawable.ic_avatar)
                    error(R.drawable.ic_avatar)
                    transformations(CircleCropTransformation())
                }
            }
            box.addView(s.root)
        }
    }

    companion object {
        /** Elenco só com nomes (lista Xtream sem TMDB): "Ator A, Ator B" vira membros sem foto. */
        fun fromNames(cast: String): List<CastMember> =
            cast.split(',', ';', '/').map { it.trim() }.filter { it.isNotEmpty() }.map { CastMember(it) }

        fun membersOf(info: VodInfo?): List<CastMember> =
            info?.castList?.takeIf { it.isNotEmpty() } ?: fromNames(info?.cast.orEmpty())
    }
}
