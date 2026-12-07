package com.xtreamtv.home

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.animation.ValueAnimator
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.xtreamtv.R
import com.xtreamtv.XtreamApp

/**
 * Primeira tela do app: "Escolha um perfil". Lista os perfis, com o "+" para criar um novo.
 * OK escolhe o perfil; segurar OK (ou toque longo) edita ou exclui.
 * Aberta pelo botão de perfil da Home (extra "switch"), só volta para a Home depois de escolher.
 */
class ProfileActivity : AppCompatActivity() {

    private lateinit var store: ProfileStore
    private lateinit var list: RecyclerView
    private var switching = false
    private var introRunning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_profile)
        store = ProfileStore(this)
        switching = intent.getBooleanExtra("switch", false)

        list = findViewById(R.id.profileList)
        list.layoutManager = LinearLayoutManager(this)
        refresh()
        // Sem perfis ainda: aparece só o "+ Novo perfil"; o nome só é pedido depois que a pessoa escolhê-lo.
        showLastCrash()
        if (!switching && savedInstanceState == null) playIntro()
    }

    // ---------- abertura animada ----------
    /** Logo que surge com zoom, brilho e espaçamento de letras, uma linha que abre, e some revelando os perfis. */
    private fun playIntro() {
        val intro = findViewById<View>(R.id.intro)
        val logo = findViewById<TextView>(R.id.introLogo)
        val line = findViewById<View>(R.id.introLine)
        val accent = ContextCompat.getColor(this, R.color.pb_accent)

        introRunning = true
        intro.visibility = View.VISIBLE
        list.visibility = View.INVISIBLE
        logo.scaleX = 0.6f; logo.scaleY = 0.6f

        // espaçamento das letras fecha e o brilho pulsa
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1300
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                logo.letterSpacing = 0.35f * (1f - t) + 0.02f
                logo.setShadowLayer(8f + 28f * kotlin.math.sin(t * Math.PI).toFloat(), 0f, 0f, accent)
            }
            start()
        }
        logo.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(1100)
            .setInterpolator(OvershootInterpolator(1.1f)).start()
        line.animate().scaleX(1f).setStartDelay(500).setDuration(900)
            .setInterpolator(DecelerateInterpolator()).withEndAction {
                // segura um instante e sai
                logo.animate().scaleX(1.12f).scaleY(1.12f).setStartDelay(350).setDuration(450).start()
                intro.animate().alpha(0f).setStartDelay(350).setDuration(450)
                    .withEndAction { endIntro() }.start()
            }.start()
    }

    private fun endIntro() {
        if (!introRunning) return
        introRunning = false
        val intro = findViewById<View>(R.id.intro)
        intro.animate().cancel()
        intro.visibility = View.GONE
        list.alpha = 0f
        list.visibility = View.VISIBLE
        list.animate().alpha(1f).setDuration(350).start()
        list.post { list.getChildAt(0)?.findViewById<View>(R.id.avatarBox)?.requestFocus() }
    }

    /** Qualquer tecla/toque pula a abertura. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (introRunning) { if (event.action == KeyEvent.ACTION_UP) endIntro(); return true }
        return super.dispatchKeyEvent(event)
    }

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        if (introRunning) { endIntro(); return true }
        return super.onTouchEvent(event)
    }

    /** Se o app fechou sozinho da última vez, mostra o erro registrado (para enviar ao desenvolvedor). */
    private fun showLastCrash() {
        val f = java.io.File(filesDir, XtreamApp.CRASH_FILE)
        if (!f.isFile) return
        val text = runCatching { f.readText() }.getOrDefault("")
        f.delete()
        if (text.isBlank()) return
        AlertDialog.Builder(this)
            .setTitle("O app fechou da última vez")
            .setMessage(text.take(1800))
            .setPositiveButton("OK", null)
            .show()
    }

    private fun refresh() {
        list.adapter = ProfileAdapter(
            store.all(), canAdd = store.all().size < ProfileStore.MAX,
            onPick = ::pick, onEdit = { showEditor(it) }, onAdd = { showEditor(null) }
        )
        list.post { list.getChildAt(0)?.findViewById<View>(R.id.avatarBox)?.requestFocus() }
    }

    private fun pick(p: Profile) {
        store.currentId = p.id
        if (!switching) startActivity(Intent(this, HomeActivity::class.java))
        finish()
    }

    /** Cria (existing == null) ou edita um perfil: foto (sorteada), nome minimalista. */
    private fun showEditor(existing: Profile?) {
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val view = layoutInflater.inflate(R.layout.dialog_profile_editor, null)
        val preview = view.findViewById<ImageView>(R.id.edPreview)
        val name = view.findViewById<EditText>(R.id.edName)
        val row1 = view.findViewById<LinearLayout>(R.id.edRow1)
        val row2 = view.findViewById<LinearLayout>(R.id.edRow2)
        val accent = ContextCompat.getColor(this, R.color.pb_accent)

        val color = existing?.color ?: ProfileStore.COLORS[store.all().size % ProfileStore.COLORS.size]
        val rnd = java.util.Random()
        val seeds = IntArray(8) { AvatarDrawable.randomSeed(rnd) }
        if (existing != null && existing.avatar >= 0) seeds[0] = existing.avatar
        var chosen = existing?.avatar ?: seeds[0]          // -1 = só a inicial
        existing?.name?.let { name.setText(it) }

        fun letter() = name.text.toString().trim().firstOrNull()?.uppercase() ?: "?"
        fun drawableFor(seed: Int) = AvatarDrawable(seed, letter(), color, 14f)

        // tiles: [inicial] + 8 sorteados + [sortear]
        val tiles = mutableListOf<ImageView>()      // índice 0 = inicial, 1..8 = sorteados
        val tileSeed = IntArray(9)
        fun refreshRings() {
            tiles.forEachIndexed { i, v ->
                val d = v.drawable as AvatarDrawable
                d.ring = tileSeed[i] == chosen
                d.ringColor = accent
            }
            preview.setImageDrawable(drawableFor(chosen))
        }
        fun fillTiles() {
            tileSeed[0] = -1
            for (i in 1..8) tileSeed[i] = seeds[i - 1]
            tiles.forEachIndexed { i, v -> v.setImageDrawable(drawableFor(tileSeed[i])) }
            refreshRings()
        }
        fun tile(): ImageView = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(px(40), px(40)).apply { marginEnd = px(8) }
            scaleType = ImageView.ScaleType.FIT_XY
            isFocusable = true; isClickable = true
        }
        for (i in 0..8) {
            val v = tile(); tiles += v
            (if (i < 5) row1 else row2).addView(v)
            v.setOnClickListener { chosen = tileSeed[i]; refreshRings() }
        }
        // sortear outras fotos
        row2.addView(TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(px(40), px(40))
            gravity = android.view.Gravity.CENTER
            text = "\u21BB"; textSize = 20f; setTextColor(Color.WHITE)
            background = ContextCompat.getDrawable(this@ProfileActivity, R.drawable.bg_input)
            contentDescription = "Sortear outras fotos"
            isFocusable = true; isClickable = true
            setOnClickListener {
                for (i in seeds.indices) seeds[i] = AvatarDrawable.randomSeed(rnd)
                chosen = seeds[0]
                fillTiles()
            }
        })
        fillTiles()
        name.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                tiles[0].setImageDrawable(drawableFor(-1)); refreshRings()
            }
        })

        // painel minimalista: sem a barra de botões padrão, os botões ficam no próprio layout
        val dialog = AlertDialog.Builder(this).setView(view).create()
        dialog.window?.setBackgroundDrawableResource(R.drawable.bg_dialog)
        view.findViewById<View>(R.id.edCancel).setOnClickListener { dialog.dismiss() }
        view.findViewById<View>(R.id.edDelete).apply {
            if (existing != null) {
                visibility = View.VISIBLE
                setOnClickListener { dialog.dismiss(); confirmDelete(existing) }
            }
        }
        view.findViewById<View>(R.id.edSave).setOnClickListener {
            val n = name.text.toString().trim()
            if (n.isEmpty()) { name.error = "Digite um nome"; return@setOnClickListener }
            if (existing == null) store.add(n, color, chosen) else store.update(existing.id, n, color, chosen)
            dialog.dismiss()
            refresh()
        }
        dialog.show()
    }

    private fun confirmDelete(p: Profile) {
        AlertDialog.Builder(this)
            .setTitle("Excluir ${p.name}?")
            .setMessage("O histórico de \"Continuar assistindo\" deste perfil também será apagado.")
            .setPositiveButton("Excluir") { _, _ ->
                store.delete(p.id)
                Toast.makeText(this, "Perfil excluído", Toast.LENGTH_SHORT).show()
                refresh()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }
}

/** Lista de perfis; o perfil com foco cresce e mostra o nome ao lado (como na Netflix). */
private class ProfileAdapter(
    private val profiles: List<Profile>,
    private val canAdd: Boolean,
    private val onPick: (Profile) -> Unit,
    private val onEdit: (Profile) -> Unit,
    private val onAdd: () -> Unit
) : RecyclerView.Adapter<ProfileAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val box: View = v.findViewById(R.id.avatarBox)
        val initial: TextView = v.findViewById(R.id.avatarInitial)
        val image: ImageView = v.findViewById(R.id.avatarImage)
        val name: TextView = v.findViewById(R.id.profileName)
    }

    override fun getItemCount() = profiles.size + if (canAdd) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_profile, parent, false))

    override fun onBindViewHolder(h: VH, position: Int) {
        val dp = h.itemView.resources.displayMetrics.density
        val p = profiles.getOrNull(position)

        // só o "+ Novo perfil" usa a caixa com borda; os perfis usam o desenho da foto
        fun addShape(focused: Boolean) = GradientDrawable().apply {
            cornerRadius = 8 * dp
            setColor(0x00000000)
            setStroke((if (focused) 3 else 2).times(dp).toInt(), if (focused) Color.WHITE else 0xFF808080.toInt())
        }

        val art = p?.let { AvatarDrawable.of(it, 14f) }
        h.image.visibility = if (art != null) View.VISIBLE else View.GONE
        h.image.setImageDrawable(art)
        h.initial.visibility = if (art != null) View.GONE else View.VISIBLE
        h.initial.text = "+"
        h.initial.textSize = 30f
        h.name.text = p?.name ?: "Novo perfil"
        h.box.background = if (art == null) addShape(false) else null

        h.box.setOnClickListener { if (p != null) onPick(p) else onAdd() }
        h.box.setOnLongClickListener { p?.let { onEdit(it) }; p != null }
        h.box.setOnFocusChangeListener { _, focused ->
            if (art != null) art.ring = focused else h.box.background = addShape(focused)
            h.name.visibility = if (focused) View.VISIBLE else View.INVISIBLE
            val s = if (focused) 1.45f else 1f
            h.box.animate().scaleX(s).scaleY(s).setDuration(150).start()
            h.box.translationZ = if (focused) 8f else 0f
        }
    }
}
