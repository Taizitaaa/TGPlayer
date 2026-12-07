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

    /** Cria (existing == null) ou edita um perfil. */
    private fun showEditor(existing: Profile?) {
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(22), px(8), px(22), 0)
        }
        val name = EditText(this).apply {
            hint = "Nome do perfil"
            setText(existing?.name.orEmpty())
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            filters = arrayOf(InputFilter.LengthFilter(16))
        }
        root.addView(name)

        var color = existing?.color ?: ProfileStore.COLORS[store.all().size % ProfileStore.COLORS.size]
        val swatches = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val dots = mutableListOf<GradientDrawable>()
        fun mark() = dots.forEachIndexed { i, d ->
            d.setStroke(if (ProfileStore.COLORS[i] == color) px(3) else 0, Color.WHITE)
        }
        ProfileStore.COLORS.forEach { c ->
            val d = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c) }
            dots += d
            swatches.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(px(28), px(28)).apply { marginEnd = px(8); topMargin = px(16) }
                background = d
                isFocusable = true
                isClickable = true
                setOnClickListener { color = c; mark() }
                setOnFocusChangeListener { _, f -> if (f) { color = c; mark() } }
            })
        }
        root.addView(swatches)
        mark()

        val b = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Novo perfil" else "Editar perfil")
            .setView(root)
            .setPositiveButton("Salvar", null)
            .setNegativeButton("Cancelar", null)
        if (existing != null) b.setNeutralButton("Excluir") { _, _ -> confirmDelete(existing) }
        val dialog = b.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val n = name.text.toString().trim()
                if (n.isEmpty()) { name.error = "Digite um nome"; return@setOnClickListener }
                if (existing == null) store.add(n, color) else store.update(existing.id, n, color)
                dialog.dismiss()
                refresh()
            }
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
        val name: TextView = v.findViewById(R.id.profileName)
    }

    override fun getItemCount() = profiles.size + if (canAdd) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_profile, parent, false))

    override fun onBindViewHolder(h: VH, position: Int) {
        val dp = h.itemView.resources.displayMetrics.density
        val p = profiles.getOrNull(position)

        fun shape(focused: Boolean) = GradientDrawable().apply {
            cornerRadius = 8 * dp
            if (p != null) setColor(p.color) else setColor(0x00000000)
            when {
                focused -> setStroke((3 * dp).toInt(), Color.WHITE)
                p == null -> setStroke((2 * dp).toInt(), 0xFF6B7385.toInt())
            }
        }

        h.initial.text = p?.name?.firstOrNull()?.uppercase() ?: "+"
        h.initial.textSize = if (p == null) 30f else 24f
        h.name.text = p?.name ?: "Novo perfil"
        h.box.background = shape(false)

        h.box.setOnClickListener { if (p != null) onPick(p) else onAdd() }
        h.box.setOnLongClickListener { p?.let { onEdit(it) }; p != null }
        h.box.setOnFocusChangeListener { _, focused ->
            h.box.background = shape(focused)
            h.name.visibility = if (focused) View.VISIBLE else View.INVISIBLE
            val s = if (focused) 1.45f else 1f
            h.box.animate().scaleX(s).scaleY(s).setDuration(150).start()
            h.box.translationZ = if (focused) 8f else 0f
        }
    }
}
