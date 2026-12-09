package com.xtreamtv.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import com.xtreamtv.R
import kotlin.math.max

/**
 * LinearLayout com vidro fosco de verdade (glassmorphism): copia o que está ATRÁS dele (o "irmão" que o pai
 * desenha por baixo), reduz, desfoca e pinta no fundo da barra. O drawable de fundo (borda, brilho, tinta)
 * entra por cima, e os ícones por cima de tudo.
 *
 * Custo baixo de propósito: a captura é numa miniatura (1/6 do tamanho), no máximo ~7 vezes por segundo,
 * e só redesenha quando o que está atrás muda. Se a captura falhar por qualquer motivo (ex.: bitmap de
 * hardware), a barra simplesmente fica com o vidro "estático" do drawable de fundo, sem quebrar nada.
 */
class GlassBlurLinearLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private var cornerPx = 24f * density
    private var blurRadius = 4                 // em pixels da miniatura (≈ 32 px reais com downscale 8)
    private val downscale = 8f
    private val passes = 3                     // 3 passadas de box blur ≈ gaussiano (sem "quadradinhos")
    private val minIntervalMs = 140L

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        // material "fosco" da Apple: cores de trás mais vivas (saturação) e um pouco mais escuras para o ícone branco ler bem
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply {
            setSaturation(1.8f)
            postConcat(ColorMatrix(floatArrayOf(
                0.78f, 0f, 0f, 0f, 0f,
                0f, 0.78f, 0f, 0f, 0f,
                0f, 0f, 0.78f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )))
        })
        isDither = true
    }
    private val dst = Rect()
    private val loc = IntArray(2)
    private val ploc = IntArray(2)

    private var small: Bitmap? = null
    private var smallCanvas: Canvas? = null
    private var px = IntArray(0)
    private var tmp = IntArray(0)
    private var lastHash = 0
    private var ready = false
    private var failed = false
    private var capturing = false
    private var trailing = false
    private var lastMs = 0L

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.GlassBlur)
        try {
            cornerPx = a.getDimension(R.styleable.GlassBlur_glassRadius, cornerPx)
            blurRadius = a.getInteger(R.styleable.GlassBlur_glassBlur, blurRadius).coerceIn(1, 8)
        } finally {
            a.recycle()
        }
        if (!isInEditMode) blurRadius = PlayerPrefs(context).glassBlur   // o que a pessoa escolheu em Configurações
        setWillNotDraw(false)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, minOf(cornerPx, minOf(view.width, view.height) / 2f))
            }
        }
        clipToOutline = true
    }

    /** Relê o nível salvo em Configurações e redesenha o vidro na hora. */
    fun reloadBlur() {
        val level = PlayerPrefs(context).glassBlur
        if (level == blurRadius) return
        blurRadius = level
        ready = false
        lastHash = 0
        invalidate()
    }

    private val trailingRun = Runnable { trailing = false; invalidate() }

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        if (!capturing && !failed && isShown && width > 0 && height > 0) {
            val now = SystemClock.uptimeMillis()
            val wait = minIntervalMs - (now - lastMs)
            if (wait <= 0L) {
                lastMs = now
                if (refresh()) invalidate()          // só redesenha se o fundo mudou
            } else if (!trailing) {
                trailing = true
                postDelayed(trailingRun, wait)       // garante a última atualização depois do intervalo
            }
        }
        true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(preDraw)
    }

    override fun onDetachedFromWindow() {
        if (viewTreeObserver.isAlive) viewTreeObserver.removeOnPreDrawListener(preDraw)
        removeCallbacks(trailingRun)
        trailing = false
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        small?.recycle()
        small = null; smallCanvas = null; ready = false
        if (w > 0 && h > 0) {
            val bw = max(1, (w / downscale).toInt())
            val bh = max(1, (h / downscale).toInt())
            val b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            small = b
            smallCanvas = Canvas(b)
            px = IntArray(bw * bh)
            tmp = IntArray(bw * bh)
        }
        invalidateOutline()
    }

    /** Copia a região de trás, desfoca e devolve true se o resultado mudou. */
    private fun refresh(): Boolean {
        val parentView = parent as? View ?: return false
        val bmp = small ?: return false
        val c = smallCanvas ?: return false
        getLocationInWindow(loc)
        parentView.getLocationInWindow(ploc)
        val dx = (loc[0] - ploc[0]).toFloat()
        val dy = (loc[1] - ploc[1]).toFloat()

        bmp.eraseColor(0xFF141414.toInt())   // cor de fundo do app: se nada desenhar atrás, o vidro não fica transparente/preto
        c.save()
        c.scale(bmp.width / width.toFloat(), bmp.height / height.toFloat())
        c.translate(-dx, -dy)
        capturing = true
        try {
            val group = parentView as? android.view.ViewGroup
            if (group == null) {
                parentView.draw(c)
            } else {
                val me = group.indexOfChild(this)
                for (i in 0 until me) {                    // só o que o pai desenha POR BAIXO desta barra
                    val ch = group.getChildAt(i)
                    if (ch.visibility != View.VISIBLE || ch.alpha <= 0f) continue
                    val cs = c.save()
                    c.translate(ch.left + ch.translationX, ch.top + ch.translationY)
                    if (ch.alpha < 1f) c.saveLayerAlpha(0f, 0f, ch.width.toFloat(), ch.height.toFloat(), (ch.alpha * 255).toInt())
                    ch.draw(c)
                    c.restoreToCount(cs)
                }
            }
        } catch (t: Throwable) {
            failed = true
            ready = false
            return false
        } finally {
            capturing = false
            c.restore()
        }

        val w = bmp.width
        val h = bmp.height
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        repeat(passes) {
            boxBlur(px, tmp, w, h, blurRadius, horizontal = true)
            boxBlur(tmp, px, w, h, blurRadius, horizontal = false)
        }
        var hash = 1
        for (p in px) hash = hash * 31 + p
        val changed = !ready || hash != lastHash
        lastHash = hash
        if (changed) bmp.setPixels(px, 0, w, 0, 0, w, h)
        ready = true
        return changed
    }

    private fun boxBlur(src: IntArray, out: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val n = 2 * r + 1
        val lines = if (horizontal) h else w
        val len = if (horizontal) w else h
        val step = if (horizontal) 1 else w
        for (l in 0 until lines) {
            val base = if (horizontal) l * w else l
            var rr = 0; var g = 0; var b = 0
            for (k in -r..r) {
                val p = src[base + k.coerceIn(0, len - 1) * step]
                rr += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF
            }
            for (i in 0 until len) {
                out[base + i * step] = (0xFF shl 24) or ((rr / n) shl 16) or ((g / n) shl 8) or (b / n)
                val add = src[base + (i + r + 1).coerceAtMost(len - 1) * step]
                val sub = src[base + (i - r).coerceAtLeast(0) * step]
                rr += ((add shr 16) and 0xFF) - ((sub shr 16) and 0xFF)
                g += ((add shr 8) and 0xFF) - ((sub shr 8) and 0xFF)
                b += (add and 0xFF) - (sub and 0xFF)
            }
        }
    }

    override fun draw(canvas: Canvas) {
        if (capturing) return                // não desenha a si mesma dentro da própria captura
        val bmp = small
        if (ready && !failed && bmp != null) {
            dst.set(0, 0, width, height)
            canvas.drawBitmap(bmp, null, dst, paint)
        }
        super.draw(canvas)                   // fundo de vidro (borda/brilho/tinta) + ícones por cima
    }
}
