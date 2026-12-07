package com.xtreamtv.home

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.xtreamtv.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** Tela para entrar com a lista: Xtream Codes, link M3U ou arquivo M3U. */
class SourceActivity : AppCompatActivity() {

    private lateinit var store: SourceStore
    private var type = SourceType.XTREAM
    private var fileUri = ""
    private var server: SourceServer? = null

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            fileUri = uri.toString()
            find<TextView>(R.id.txtFile).text = uri.lastPathSegment ?: uri.toString()
        }
    }

    private fun <T : View> find(id: Int): T = findViewById(id)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_source)
        store = SourceStore(this)

        val opts = mapOf(
            SourceType.XTREAM to find<TextView>(R.id.optXtream),
            SourceType.M3U_URL to find<TextView>(R.id.optM3uUrl),
            SourceType.M3U_FILE to find<TextView>(R.id.optM3uFile)
        )
        opts.forEach { (t, v) ->
            v.setOnClickListener { select(t, opts) }
            v.setOnFocusChangeListener { _, f -> if (f) select(t, opts) }
        }

        find<TextView>(R.id.optQr).apply {
            setOnClickListener { selectQr(opts) }
            setOnFocusChangeListener { _, f -> if (f) selectQr(opts) }
        }

        find<EditText>(R.id.edTmdb).setText(Tmdb.key)
        store.load()?.let { c ->
            find<EditText>(R.id.edServer).setText(c.server)
            find<EditText>(R.id.edUser).setText(c.user)
            find<EditText>(R.id.edPass).setText(c.pass)
            find<EditText>(R.id.edM3u).setText(c.m3uUrl)
            find<EditText>(R.id.edUa).setText(c.userAgent)
            find<CheckBox>(R.id.chkHls).isChecked = c.useHls
            fileUri = c.m3uFileUri
            if (fileUri.isNotEmpty()) find<TextView>(R.id.txtFile).text = Uri.parse(fileUri).lastPathSegment
            type = c.type
        }
        select(type, opts)

        find<View>(R.id.btnPickFile).setOnClickListener {
            pickFile.launch(arrayOf("audio/x-mpegurl", "application/x-mpegURL", "application/vnd.apple.mpegurl", "text/plain", "*/*"))
        }
        find<View>(R.id.btnEnter).setOnClickListener { enter() }
    }

    private fun showAdvanced(show: Boolean) {
        val v = if (show) View.VISIBLE else View.GONE
        find<View>(R.id.edUa).visibility = v
        find<View>(R.id.edTmdb).visibility = v
        find<View>(R.id.txtTmdbHint).visibility = v
        find<View>(R.id.chkHls).visibility = v
        find<View>(R.id.btnEnter).visibility = v
    }

    private fun select(t: SourceType, opts: Map<SourceType, TextView>) {
        stopQr()
        find<View>(R.id.panelQr).visibility = View.GONE
        find<View>(R.id.optQr).isActivated = false
        showAdvanced(true)
        type = t
        opts.forEach { (k, v) -> v.isActivated = k == t }
        find<View>(R.id.panelXtream).visibility = if (t == SourceType.XTREAM) View.VISIBLE else View.GONE
        find<View>(R.id.panelM3uUrl).visibility = if (t == SourceType.M3U_URL) View.VISIBLE else View.GONE
        find<View>(R.id.panelM3uFile).visibility = if (t == SourceType.M3U_FILE) View.VISIBLE else View.GONE
    }

    private fun text(id: Int) = find<EditText>(id).text.toString().trim()

    /** Converte links get.php?username=..&password=.. em modo Xtream. */
    private fun prepare(c: SourceConfig): SourceConfig {
        var cfg = c
        if (cfg.type == SourceType.M3U_URL) fromGetPhp(cfg.m3uUrl)?.let { (s, u, p) ->
            cfg = cfg.copy(type = SourceType.XTREAM, server = normalizeServer(s), user = u, pass = p)
        }
        return cfg
    }

    private fun isMissing(cfg: SourceConfig) = when (cfg.type) {
        SourceType.XTREAM -> cfg.server.isBlank() || cfg.user.isBlank() || cfg.pass.isBlank()
        SourceType.M3U_URL -> cfg.m3uUrl.isBlank()
        SourceType.M3U_FILE -> cfg.m3uFileUri.isBlank()
    }

    private fun enter() {
        val cfg = prepare(SourceConfig(
            type = type,
            server = normalizeServer(text(R.id.edServer)),
            user = text(R.id.edUser), pass = text(R.id.edPass),
            m3uUrl = text(R.id.edM3u), m3uFileUri = fileUri,
            userAgent = text(R.id.edUa), useHls = find<CheckBox>(R.id.chkHls).isChecked
        ))
        if (isMissing(cfg)) { status("Preencha os campos da lista.", true); return }

        val tmdbKey = text(R.id.edTmdb)
        status("Verificando a lista…", false)
        lifecycleScope.launch {
            // chave do TMDB é opcional: vazio desliga; se preencheu, confere antes de guardar
            if (tmdbKey != Tmdb.key) {
                if (tmdbKey.isNotEmpty() && withContext(Dispatchers.IO) { Tmdb.check(tmdbKey) } == false) {
                    status("A chave do TMDB não foi aceita. Confira ou deixe o campo vazio.", true); return@launch
                }
                Tmdb.key = tmdbKey
            }
            val error = withContext(Dispatchers.IO) { verifyAndSave(cfg) }
            if (error == null) { setResult(RESULT_OK); finish() } else status(error, true)
        }
    }

    /** Valida e salva a lista. Devolve null se deu certo, ou a mensagem de erro. */
    private suspend fun verifyAndSave(input: SourceConfig): String? {
        var cfg = input
        var ua: String? = null
        var resolved: String? = null
        val error = validate(cfg, { ua = it }, { resolved = it })
        if (error != null) return error
        // se só funcionou com outro User-Agent, guarda (o player também vai usar)
        if (cfg.userAgent.isBlank() && !ua.isNullOrBlank()) cfg = cfg.copy(userAgent = ua!!)
        if (cfg.type == SourceType.XTREAM && !resolved.isNullOrBlank() && resolved != cfg.server)
            cfg = cfg.copy(server = resolved!!)      // http/https que funcionou
        store.save(cfg)
        return null
    }

    // ---------- QR Code (lista enviada pelo celular) ----------
    private fun selectQr(opts: Map<SourceType, TextView>) {
        opts.values.forEach { it.isActivated = false }
        find<View>(R.id.optQr).isActivated = true
        find<View>(R.id.panelXtream).visibility = View.GONE
        find<View>(R.id.panelM3uUrl).visibility = View.GONE
        find<View>(R.id.panelM3uFile).visibility = View.GONE
        find<View>(R.id.panelQr).visibility = View.VISIBLE
        showAdvanced(false)
        startQr()
    }

    private fun startQr() {
        if (server == null) {
            server = runCatching { SourceServer(::onQrSubmit).also { it.start(5000, true) } }.getOrNull()
        }
        val img = find<ImageView>(R.id.imgQr)
        val url = server?.url()
        if (url == null) {
            img.setImageDrawable(null)
            find<TextView>(R.id.txtQrUrl).text = "Sem rede local. Conecte a TV ao Wi-Fi ou cabo e abra esta aba de novo."
            return
        }
        find<TextView>(R.id.txtQrUrl).text = url
        status("Aguardando o envio pelo celular…", false)
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.Default) { QrCode.bitmap(url, 480) }
            img.setImageBitmap(bmp)
        }
    }

    private fun stopQr() { server?.stop(); server = null }

    /** Chamado na thread do servidor quando o celular envia o formulário. */
    private fun onQrSubmit(raw: SourceConfig): String? {
        val cfg = prepare(raw.copy(server = normalizeServer(raw.server)))
        if (isMissing(cfg)) return "Preencha todos os campos da lista."
        runOnUiThread { status("Lista recebida. Verificando…", false) }
        val error = runBlocking { verifyAndSave(cfg) }
        runOnUiThread {
            if (error == null) { setResult(RESULT_OK); finish() } else status(error, true)
        }
        return error
    }

    override fun onDestroy() {
        stopQr()
        super.onDestroy()
    }

    private fun fromGetPhp(url: String): Triple<String, String, String>? {
        val u = runCatching { Uri.parse(url) }.getOrNull() ?: return null
        val user = u.getQueryParameter("username") ?: return null
        val pass = u.getQueryParameter("password") ?: return null
        val port = if (u.port > 0) ":${u.port}" else ""
        return Triple("${u.scheme}://${u.host}$port", user, pass)
    }

    private suspend fun validate(
        c: SourceConfig,
        onUa: (String?) -> Unit = {},
        onServer: (String) -> Unit = {}
    ): String? = try {
        val http = OkHttpClient.Builder().addInterceptor { ch ->
            val req = ch.request()
            // só define o UA padrão se a requisição não trouxe um (o XtreamApi testa alternativos)
            ch.proceed(
                if (req.header("User-Agent") != null) req
                else req.newBuilder().header("User-Agent", c.userAgent.ifBlank { "Mozilla/5.0" }).build()
            )
        }.build()
        when (c.type) {
            SourceType.XTREAM ->
                XtreamApi(c.server, c.user, c.pass, http).let { api ->
                    if (api.authenticate()) { onUa(api.workingUa); onServer(api.resolvedServer); null }
                    else "Servidor, usuário ou senha incorretos."
                }
            SourceType.M3U_URL -> {
                val body = http.newCall(Request.Builder().url(c.m3uUrl).build()).execute().use { it.body?.string().orEmpty() }
                if (M3uParser.parse(body).isEmpty()) "A lista não tem nenhum item válido." else null
            }
            SourceType.M3U_FILE -> {
                val body = contentResolver.openInputStream(Uri.parse(c.m3uFileUri))!!.bufferedReader().use { it.readText() }
                if (M3uParser.parse(body).isEmpty()) "O arquivo não tem nenhum item válido." else null
            }
        }
    } catch (e: Exception) {
        "Não foi possível abrir a lista: ${e.message}"
    }

    private fun status(msg: String, error: Boolean) = runOnUiThread {
        find<TextView>(R.id.txtStatus).apply {
            text = msg
            setTextColor(if (error) 0xFFFF7B7B.toInt() else 0xFFB3B3B3.toInt())
        }
    }
}
