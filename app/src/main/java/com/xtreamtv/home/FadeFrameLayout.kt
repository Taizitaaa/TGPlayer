package com.xtreamtv.home

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.util.AttributeSet
import android.widget.FrameLayout
import com.xtreamtv.R

/**
 * Moldura que dissolve a própria imagem (e o trailer) nas bordas esquerda, de cima e de baixo, deixando
 * o conteúdo transparente na ponta. Assim a foto grande se funde com o fundo desfocado da tela, sem a faixa
 * escura de "divisão" que os degradês sólidos deixavam.
 */
class FadeFrameLayout @JvmOverloads constructor(
    ctx: Context, attrs: AttributeSet? = null, defStyle: Int = 0
) : FrameLayout(ctx, attrs, defStyle) {

    private var fadeLeft = 0f
    private var fadeTop = 0f
    private var fadeBottom = 0f
    private val paint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private var left: LinearGradient? = null
    private var top: LinearGradient? = null
    private var bottom: LinearGradient? = null

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.FadeFrame)
        fadeLeft = a.getDimension(R.styleable.FadeFrame_fadeLeft, 0f)
        fadeTop = a.getDimension(R.styleable.FadeFrame_fadeTop, 0f)
        fadeBottom = a.getDimension(R.styleable.FadeFrame_fadeBottom, 0f)
        a.recycle()
        setWillNotDraw(false)
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        val clear = 0x00000000
        val solid = 0xFF000000.toInt()
        val mid = 0x99000000.toInt()
        left = if (fadeLeft > 0f) LinearGradient(0f, 0f, minOf(fadeLeft, w.toFloat()), 0f,
            intArrayOf(clear, mid, solid), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP) else null
        top = if (fadeTop > 0f) LinearGradient(0f, 0f, 0f, fadeTop, clear, solid, Shader.TileMode.CLAMP) else null
        bottom = if (fadeBottom > 0f) LinearGradient(0f, h - fadeBottom, 0f, h.toFloat(),
            intArrayOf(solid, mid, clear), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP) else null
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (left == null && top == null && bottom == null) { super.dispatchDraw(canvas); return }
        val w = width.toFloat(); val h = height.toFloat()
        val sc = canvas.saveLayer(0f, 0f, w, h, null)
        super.dispatchDraw(canvas)
        for (g in listOf(left, top, bottom)) {
            if (g == null) continue
            paint.shader = g
            canvas.drawRect(0f, 0f, w, h, paint)      // DST_IN: multiplica a transparência da imagem pelo degradê
        }
        paint.shader = null
        canvas.restoreToCount(sc)
    }
}
