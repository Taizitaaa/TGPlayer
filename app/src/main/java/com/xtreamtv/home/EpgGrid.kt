package com.xtreamtv.home

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.View
import com.xtreamtv.R
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** Janela de tempo da grade de programação: começa na última meia hora cheia e mostra [WINDOW_MS]. */
class EpgTimeline {
    var start = 0L; private set
    var now = 0L; private set
    val end get() = start + WINDOW_MS
    val length get() = WINDOW_MS

    init { update() }

    fun update(nowMs: Long = System.currentTimeMillis()) {
        now = nowMs
        val off = TimeZone.getDefault().getOffset(nowMs)
        start = (nowMs + off) / STEP_MS * STEP_MS - off
    }

    /** Posição (0..1) de um instante dentro da janela. */
    fun frac(ms: Long) = (ms - start).toFloat() / WINDOW_MS

    companion object {
        const val STEP_MS = 30 * 60_000L
        const val WINDOW_MS = 90 * 60_000L
    }
}

private fun View.dpf(v: Float) = v * resources.displayMetrics.density

/** Uma linha da grade: os programas do canal desenhados como blocos proporcionais à duração. */
class EpgRowView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    /** null = ainda carregando; vazio = canal sem guia. */
    var programmes: List<Programme>? = null
        set(v) { field = v?.flattened(); invalidate() }
    var highlight = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var timeline: EpgTimeline? = null

    private val block = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = dpf(14f) }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB3FFFFFF.toInt(); strokeWidth = dpf(1.5f) }
    private val rect = RectF()

    override fun onDraw(c: Canvas) {
        val tl = timeline ?: return
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f) return
        val gap = dpf(3f); val radius = dpf(8f); val pad = dpf(14f)
        val list = programmes

        if (list.isNullOrEmpty()) {
            // canal sem guia (ou ainda carregando): um bloco só, como os programas
            rect.set(gap, 0f, w, h)
            block.color = if (highlight) FOCUS_LIVE else LIVE
            c.drawRoundRect(rect, radius, radius, block)
            if (list != null) {
                text.color = 0x99FFFFFF.toInt()
                c.drawText(context.getString(R.string.epg_no_info), pad, baseline(h), text)
            }
        } else for (p in list) {
            val s = maxOf(p.startMs, tl.start); val e = minOf(p.stopMs, tl.end)
            if (e <= s) continue
            val x0 = tl.frac(s) * w + if (p.startMs >= tl.start) gap else 0f
            val x1 = tl.frac(e) * w
            if (x1 - x0 < dpf(4f)) continue
            rect.set(x0, 0f, x1, h)
            val live = p.startMs <= tl.now && p.stopMs > tl.now
            // todo programa é um bloco preenchido de cantos arredondados, sem borda (o agora é um pouco mais claro;
            // a linha com o foco fica bem mais clara)
            block.color = if (highlight) (if (live) FOCUS_LIVE else FOCUS_NEXT) else (if (live) LIVE else NEXT)
            c.drawRoundRect(rect, radius, radius, block)
            val avail = x1 - x0 - pad * 2
            if (avail > dpf(24f)) {
                text.color = 0xFFFFFFFF.toInt()
                // programa que começou antes da janela: o texto começa na borda esquerda visível
                val label = TextUtils.ellipsize(p.title.replace('\n', ' '), text, avail, TextUtils.TruncateAt.END).toString()
                c.save()
                c.clipRect(x0, 0f, x1, h)                           // o título nunca passa do próprio bloco
                c.drawText(label, x0 + pad, baseline(h), text)
                c.restore()
            }
        }
        val nx = tl.frac(tl.now) * w
        if (nx in 0f..w) c.drawLine(nx, 0f, nx, h, line)
    }

    private fun baseline(h: Float): Float {
        val fm = text.fontMetrics
        return h / 2f - (fm.ascent + fm.descent) / 2f
    }

    private companion object {
        // brancos translúcidos sobre o fundo: repouso, programa no ar, e as duas versões com o foco
        const val NEXT = 0x0DFFFFFF
        const val LIVE = 0x17FFFFFF
        const val FOCUS_NEXT = 0x38FFFFFF
        const val FOCUS_LIVE = 0x42FFFFFF
    }
}

/** Régua de horários (de meia em meia hora) com a marca do "agora". */
class EpgTimeBar @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    var timeline: EpgTimeline? = null
    private val hm = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = dpf(15f); color = 0xFFFFFFFF.toInt() }
    private val axis = Paint().apply { color = 0x33FFFFFF; strokeWidth = dpf(1f) }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val line = Paint().apply { color = 0xB3FFFFFF.toInt(); strokeWidth = dpf(1.5f) }

    override fun onDraw(c: Canvas) {
        val tl = timeline ?: return
        val w = width.toFloat(); val h = height.toFloat()
        val fm = text.fontMetrics
        val base = h * 0.45f - (fm.ascent + fm.descent) / 2f
        var t = tl.start
        while (t < tl.end) {
            c.drawText(hm.format(t), tl.frac(t) * w, base, text)
            t += EpgTimeline.STEP_MS
        }
        val ay = h - dpf(1f)
        c.drawLine(0f, ay, w, ay, axis)
        val nx = tl.frac(tl.now) * w
        if (nx in 0f..w) {
            c.drawLine(nx, h * 0.8f, nx, h, line)
            c.drawCircle(nx, h * 0.8f, dpf(4f), dot)
        }
    }
}
