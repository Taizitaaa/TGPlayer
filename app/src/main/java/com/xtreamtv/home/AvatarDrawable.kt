package com.xtreamtv.home

import android.graphics.*
import android.graphics.drawable.Drawable
import java.util.Random

/**
 * Foto de perfil desenhada no próprio app (sem arquivos e sem internet).
 * [seed] >= 0: rostinho gerado a partir do número (mesmo número = mesmo desenho).
 * [seed] < 0: inicial do nome sobre a cor do perfil.
 * Borda quadrada com cantos levemente arredondados ([corner] em % do lado).
 * [ring] desenha um aro (foco/seleção); também liga sozinho quando a view recebe foco.
 */
class AvatarDrawable(
    private val seed: Int,
    private val letter: String = "?",
    private val color: Int = 0xFF3E63DD.toInt(),
    private val corner: Float = 14f
) : Drawable() {

    var ring = false
        set(v) { if (field != v) { field = v; invalidateSelf() } }
    var ringColor = Color.WHITE
        set(v) { field = v; invalidateSelf() }
    private var focusRing = false

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()
    private val rect = RectF()

    companion object {
        private val BG = listOf(
            0xFF6C8EF5.toInt() to 0xFF3E4FB5.toInt(), 0xFFF58A6C.toInt() to 0xFFC24A4A.toInt(),
            0xFF5CCFA0.toInt() to 0xFF1E8A7A.toInt(), 0xFFF5C451.toInt() to 0xFFD9822B.toInt(),
            0xFFB48CF2.toInt() to 0xFF6B3FB5.toInt(), 0xFFF28CC0.toInt() to 0xFFB5407A.toInt(),
            0xFF6FD3E8.toInt() to 0xFF2B7EA6.toInt(), 0xFFA3D96B.toInt() to 0xFF3E8A3A.toInt()
        )
        private val SKIN = intArrayOf(0xFFFFDDBB.toInt(), 0xFFF1C27D.toInt(), 0xFFE0A370.toInt(), 0xFFB97A4F.toInt(), 0xFF8D5A3A.toInt(), 0xFF5E3A24.toInt())
        private val HAIR = intArrayOf(0xFF2B1B12.toInt(), 0xFF5A3825.toInt(), 0xFFC7872F.toInt(), 0xFF1B1B1F.toInt(), 0xFFB5402C.toInt(), 0xFFE8E2D0.toInt())
        private val SHIRT = intArrayOf(0xFFFFFFFF.toInt(), 0xFF262626.toInt(), 0xFFE5484D.toInt(), 0xFF3E63DD.toInt(), 0xFFF5B400.toInt(), 0xFF30A46C.toInt())

        fun of(profile: Profile, corner: Float = 14f) =
            AvatarDrawable(profile.avatar, profile.name.trim().firstOrNull()?.uppercase() ?: "?", profile.color, corner)

        fun randomSeed(r: Random = Random()) = r.nextInt(1_000_000)
    }

    override fun draw(c: Canvas) {
        val b = bounds
        val side = minOf(b.width(), b.height()).toFloat()
        if (side <= 0f) return
        c.save()
        c.translate(b.left + (b.width() - side) / 2f, b.top + (b.height() - side) / 2f)
        c.scale(side / 100f, side / 100f)
        rect.set(0f, 0f, 100f, 100f)
        clip.reset(); clip.addRoundRect(rect, corner, corner, Path.Direction.CW)
        c.clipPath(clip)

        if (seed < 0) drawLetter(c) else drawFace(c)

        if (ring || focusRing) {
            p.reset(); p.isAntiAlias = true
            p.style = Paint.Style.STROKE; p.strokeWidth = 9f
            p.color = if (focusRing) Color.WHITE else ringColor
            rect.set(0f, 0f, 100f, 100f)
            c.drawRoundRect(rect, corner, corner, p)
        }
        c.restore()
    }

    private fun drawLetter(c: Canvas) {
        c.drawColor(color)
        p.reset(); p.isAntiAlias = true
        p.color = Color.WHITE; p.textSize = 52f; p.typeface = Typeface.DEFAULT_BOLD
        p.textAlign = Paint.Align.CENTER
        val y = 50f - (p.descent() + p.ascent()) / 2f
        c.drawText(letter, 50f, y, p)
    }

    private fun drawFace(c: Canvas) {
        val r = Random(seed.toLong() * 7919L + 13L)
        fun pick(a: IntArray) = a[r.nextInt(a.size)]
        val (bg1, bg2) = BG[r.nextInt(BG.size)]
        val skin = pick(SKIN); val hair = pick(HAIR); val shirt = pick(SHIRT)
        val hairStyle = r.nextInt(6)   // 0 curto, 1 coque, 2 gorro, 3 careca, 4 orelhas de bicho, 5 cabelo longo
        val eyes = r.nextInt(3)        // 0 pontos, 1 felizes, 2 óculos
        val mouth = r.nextInt(3)       // 0 sorriso, 1 aberto, 2 reto
        val dark = 0xFF1B1B1F.toInt()

        p.reset(); p.isAntiAlias = true
        p.shader = LinearGradient(0f, 0f, 100f, 100f, bg1, bg2, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, 100f, 100f, p)
        p.shader = null

        // ombros
        p.color = shirt
        c.drawOval(RectF(16f, 74f, 84f, 134f), p)

        // atrás da cabeça
        if (hairStyle == 5) { p.color = hair; c.drawRoundRect(RectF(26f, 24f, 74f, 84f), 18f, 18f, p) }
        if (hairStyle == 4) {
            p.color = hair
            c.drawCircle(31f, 29f, 9f, p); c.drawCircle(69f, 29f, 9f, p)
            p.color = 0x55FFFFFF; c.drawCircle(31f, 29f, 4f, p); c.drawCircle(69f, 29f, 4f, p)
        }

        // cabeça
        p.color = skin
        c.drawCircle(50f, 50f, 22f, p)

        // cabelo / gorro na frente
        p.color = if (hairStyle == 2) pick(SHIRT) else hair
        when (hairStyle) {
            0, 5 -> c.drawArc(RectF(27f, 27f, 73f, 59f), 180f, 180f, true, p)
            1 -> { c.drawArc(RectF(27f, 27f, 73f, 59f), 180f, 180f, true, p); c.drawCircle(50f, 24f, 8f, p) }
            2 -> { c.drawArc(RectF(26f, 24f, 74f, 60f), 180f, 180f, true, p); c.drawRoundRect(RectF(26f, 38f, 74f, 43f), 2f, 2f, p) }
        }

        // olhos
        p.color = dark
        when (eyes) {
            0 -> { c.drawCircle(42f, 52f, 2.8f, p); c.drawCircle(58f, 52f, 2.8f, p) }
            1 -> {
                p.style = Paint.Style.STROKE; p.strokeWidth = 2.6f; p.strokeCap = Paint.Cap.ROUND
                c.drawArc(RectF(38f, 49f, 46f, 57f), 200f, 140f, false, p)
                c.drawArc(RectF(54f, 49f, 62f, 57f), 200f, 140f, false, p)
                p.style = Paint.Style.FILL
            }
            2 -> {
                p.style = Paint.Style.STROKE; p.strokeWidth = 2.2f
                c.drawCircle(41f, 52f, 6.5f, p); c.drawCircle(59f, 52f, 6.5f, p); c.drawLine(47.5f, 52f, 52.5f, 52f, p)
                p.style = Paint.Style.FILL
                c.drawCircle(41f, 52f, 2.2f, p); c.drawCircle(59f, 52f, 2.2f, p)
            }
        }

        // bochechas
        p.color = 0x33E5484D; c.drawCircle(36f, 62f, 4f, p); c.drawCircle(64f, 62f, 4f, p)

        // boca
        p.color = dark
        when (mouth) {
            0 -> { p.style = Paint.Style.STROKE; p.strokeWidth = 2.6f; p.strokeCap = Paint.Cap.ROUND
                c.drawArc(RectF(42f, 56f, 58f, 68f), 20f, 140f, false, p); p.style = Paint.Style.FILL }
            1 -> c.drawOval(RectF(46f, 61f, 54f, 68f), p)
            2 -> { p.style = Paint.Style.STROKE; p.strokeWidth = 2.6f; p.strokeCap = Paint.Cap.ROUND
                c.drawLine(44f, 65f, 56f, 65f, p); p.style = Paint.Style.FILL }
        }
    }

    override fun isStateful() = true
    override fun onStateChange(state: IntArray): Boolean {
        val f = state.contains(android.R.attr.state_focused)
        if (f == focusRing) return false
        focusRing = f; invalidateSelf(); return true
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: ColorFilter?) {}
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
