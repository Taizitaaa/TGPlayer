package com.xtreamtv.home

import android.content.Intent
import android.os.Bundle
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.xtreamtv.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Configurações: chave do TMDB, trocar de lista e procurar atualização do app. */
class SettingsActivity : AppCompatActivity() {

    private val edTmdb get() = findViewById<EditText>(R.id.edTmdb)
    private val txtStatus get() = findViewById<TextView>(R.id.txtStatus)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        edTmdb.setText(Tmdb.key)

        // aviso de que a lista está sendo carregada (some sozinho quando termina)
        val loading = findViewById<TextView>(R.id.txtLoading)
        lifecycleScope.launch {
            LoadStatus.text.collect { t ->
                loading.text = t.orEmpty()
                loading.visibility = if (t == null) android.view.View.GONE else android.view.View.VISIBLE
            }
        }

        val prefs = PlayerPrefs(this)
        val btnCast = findViewById<TextView>(R.id.btnCast)
        fun castLabel() { btnCast.text = "Mostrar elenco: " + if (prefs.showCast) "Ligado" else "Desligado" }
        castLabel()
        btnCast.setOnClickListener { prefs.showCast = !prefs.showCast; castLabel() }

        // tamanho da barra do topo: cada OK passa para o próximo tamanho (volta ao primeiro depois do último)
        val btnNavbar = findViewById<TextView>(R.id.btnNavbarSize)
        fun navbarLabel() { btnNavbar.text = "Tamanho da barra: " + PlayerPrefs.NAVBAR_SIZES[prefs.navbarSize].first }
        navbarLabel()
        btnNavbar.setOnClickListener {
            prefs.navbarSize = (prefs.navbarSize + 1) % PlayerPrefs.NAVBAR_SIZES.size
            navbarLabel()
        }

        findViewById<TextView>(R.id.btnHidden).setOnClickListener { showHidden() }
        findViewById<TextView>(R.id.btnSaveTmdb).setOnClickListener { saveTmdb() }
        findViewById<TextView>(R.id.btnChangeList).setOnClickListener {
            startActivity(Intent(this, SourceActivity::class.java))
        }
        findViewById<TextView>(R.id.btnUpdate).setOnClickListener {
            Updater.check(this, manual = true)
        }
    }

    /** Lista o que está oculto; o que for marcado volta a aparecer. */
    private fun showHidden() {
        val store = HiddenStore(this)
        val entries = store.entries()
        if (entries.isEmpty()) { status("Nada oculto.", false); return }
        val marked = BooleanArray(entries.size)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Marque o que deve voltar")
            .setMultiChoiceItems(entries.map { it.label }.toTypedArray(), marked) { _, i, on -> marked[i] = on }
            .setPositiveButton("Mostrar marcados") { _, _ -> store.restore(entries.filterIndexed { i, _ -> marked[i] }.map { it.id }) }
            .setNeutralButton("Mostrar tudo") { _, _ -> store.restore(entries.map { it.id }) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun saveTmdb() {
        val key = edTmdb.text.toString().trim()
        if (key == Tmdb.key) {      // mesma chave: serve de "testar agora"
            status("Testando o TMDB…", false)
            lifecycleScope.launch { val r = Tmdb.selfTest(); status(r, !r.startsWith("TMDB funcionando")) }
            return
        }
        if (key.isEmpty()) {
            Tmdb.key = ""
            if (!Tmdb.hasProxy) { status("TMDB desligado.", false); return }
            status("Usando o TMDB do app. Testando…", false)
            lifecycleScope.launch { val r = Tmdb.selfTest(); status(r, !r.startsWith("TMDB funcionando")) }
            return
        }
        status("Verificando a chave…", false)
        lifecycleScope.launch {
            // check() devolve false só quando o TMDB recusa a chave; null = sem rede, aceita mesmo assim
            if (withContext(Dispatchers.IO) { Tmdb.check(key) } == false) {
                status("A chave do TMDB não foi aceita. Confira ou deixe o campo vazio.", true)
            } else {
                Tmdb.key = key
                status("Chave salva. Testando…", false)
                val result = Tmdb.selfTest()
                status(result, !result.startsWith("TMDB funcionando"))
            }
        }
    }

    private fun status(msg: String, error: Boolean) {
        txtStatus.text = msg
        txtStatus.setTextColor(if (error) 0xFFFF6B6B.toInt() else 0xFFB3B3B3.toInt())
    }
}
