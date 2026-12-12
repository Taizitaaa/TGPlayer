package com.xtreamtv.home

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.Toast
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import com.xtreamtv.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * TV ao vivo dentro da página principal (aba Canais): canais à esquerda; vídeo, canal atual e
 * programação à direita. OK no canal que já está tocando (ou no vídeo) abre em tela cheia.
 *
 * A lista mostrada ([show]) muda com a categoria, mas o canal que está tocando só muda quando
 * o usuário escolhe outro canal.
 */
@OptIn(UnstableApi::class)
class LivePanel(private val activity: AppCompatActivity, private val root: View) {

    private var items: List<HomeItem> = emptyList()
    private var repo: ContentRepository? = null
    private var adapter: LiveChannelAdapter? = null
    private val list: RecyclerView = root.findViewById(R.id.channelList)
    private val playerView: PlayerView = root.findViewById(R.id.livePlayer)
    private val timeline = EpgTimeline()
    private val timeBar: EpgTimeBar = root.findViewById(R.id.timeBar)
    private val clock = SimpleDateFormat("EEE, d MMM, HH:mm", Locale.getDefault())
    private val tick = object : Runnable {
        override fun run() {
            refreshClock()
            handler.postDelayed(this, 30_000)
        }
    }

    private var playback: LivePlayback? = null
    private var playing: HomeItem? = null     // canal que está tocando
    private var index = -1                    // posição dele na lista mostrada (-1 = não está nela)
    private var infoJob: Job? = null
    private val handler = Handler(Looper.getMainLooper())
    private val limiter = Semaphore(4)        // poucas consultas de guia ao mesmo tempo
    private val hm = SimpleDateFormat("HH:mm", Locale.getDefault())

    private val catStrip: RecyclerView = root.findViewById(R.id.catStrip)
    private var catAdapter: LiveCatAdapter? = null
    private var catEntries: List<LiveCatAdapter.Entry> = emptyList()
    private var onCategory: (Int) -> Unit = {}
    private var pendingCat = -1
    private val pickCategory = Runnable { if (pendingCat >= 0) onCategory(pendingCat) }

    init {
        catStrip.layoutManager = LinearLayoutManager(activity, RecyclerView.VERTICAL, false)
        catStrip.itemAnimator = null
        list.layoutManager = LinearLayoutManager(activity)
        list.itemAnimator = null
        val box = root.findViewById<View>(R.id.videoBox)
        box.setOnClickListener { openFullscreen() }
        // cantos arredondados também no mpv: o SurfaceView precisa do próprio recorte (Android 12+)
        root.findViewById<SurfaceView>(R.id.mpvSurface).apply {
            val r = 14f * resources.displayMetrics.density
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, r)
                }
            }
            clipToOutline = true
        }
        // o quadro tem sempre a proporção 16:9 da imagem: ela o preenche inteiro, sem faixas pretas;
        // a altura vem do topo da tela e os detalhes do programa ocupam o espaço ao lado.
        box.addOnLayoutChangeListener { v, _, t, _, b, _, _, _, _ ->
            val h = b - t
            val topRow = v.parent as? View ?: return@addOnLayoutChangeListener
            if (h <= 0 || topRow.width <= 0) return@addOnLayoutChangeListener
            val w = minOf((h * 16f / 9f).toInt(), (topRow.width * 0.55f).toInt())
            if (w > 0 && kotlin.math.abs(v.layoutParams.width - w) > 2) {
                v.layoutParams = v.layoutParams.apply { width = w }
            }
        }
        timeBar.timeline = timeline
    }

    /** Chamado depois que a pessoa oculta um canal ou categoria: a tela precisa remontar a lista. */
    var onHidden: (categoryHidden: Boolean) -> Unit = {}

    val visible: Boolean get() = root.visibility == View.VISIBLE

    /** O [v] está dentro do painel? */
    fun contains(v: View): Boolean {
        var p: View? = v
        while (p != null) {
            if (p === root) return true
            p = p.parent as? View
        }
        return false
    }

    // ---------- ciclo de vida ----------

    /** Mostra o painel com a lista de canais [newItems] (a categoria [category]). */
    fun show(newItems: List<HomeItem>, category: String, repository: ContentRepository?) {
        repo = repository
        items = newItems.filter { it.payload is StreamRef }
        root.visibility = View.VISIBLE
        val hidden = HiddenStore(activity)
        if (playing?.let(hidden::isHidden) == true) dropPlaying()

        // primeira vez: começa pelo último canal assistido (se estiver na lista) ou pelo primeiro;
        // canal adulto nunca abre sozinho
        if (playing == null) {
            val last = WatchHistory(activity).last()?.takeIf { it.tab == 0 }?.url
            val safe = items.asSequence().filterNot { isAdult(it.subtitle) || isAdult(it.title) }
            playing = safe.firstOrNull { (it.payload as? StreamRef)?.url == last } ?: safe.firstOrNull()
        }
        index = indexOfPlaying()

        val a = LiveChannelAdapter(items, timeline, ::loadSchedule, { pos ->
            if (pos == index) openFullscreen() else select(pos)
        }, ::channelMenu)
        adapter = a
        list.adapter = a
        a.selected = index
        if (index >= 0) list.scrollToPosition(index)

        syncQueue()
        refreshClock()
        showInfo()
        if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) start()
    }

    /** Atualiza o relógio, a régua e a linha do "agora" (a cada 30 s). */
    private fun refreshClock() {
        timeline.update()
        root.findViewById<TextView>(R.id.clockLabel).text = clock.format(timeline.now)
            .replaceFirstChar { it.uppercase() }
        timeBar.invalidate()
        adapter?.refreshTime()
        showInfo(refreshOnly = true)
    }

    /** Barra lateral de categorias (lista vertical). [onSelect] recebe 0 = todos ou n = categoria n. */
    fun setCategories(entries: List<LiveCatAdapter.Entry>, selected: Int, onSelect: (Int) -> Unit) {
        onCategory = onSelect
        if (catAdapter != null && entries == catEntries) { catAdapter?.setSelected(selected); return }
        catEntries = entries
        val a = LiveCatAdapter(entries, selected,
            onFocus = { idx ->                         // deslizar: espera o foco assentar antes de trocar a lista
                pendingCat = idx
                handler.removeCallbacks(pickCategory)
                handler.postDelayed(pickCategory, 150)
            },
            onClick = { idx ->                         // OK: escolhe e vai para os canais
                handler.removeCallbacks(pickCategory)
                if (idx != selectedCategory) onCategory(idx)
                focusList()
            },
            onLongClick = ::categoryMenu)
        catAdapter = a
        catStrip.adapter = a
        selectedCategory = selected
    }

    private var selectedCategory = 0

    /** Destaca a categoria escolhida na faixa. */
    fun markCategory(index: Int) {
        selectedCategory = index
        catAdapter?.setSelected(index)
        val pos = catEntries.indexOfFirst { it.index == index }
        if (pos >= 0 && !catStrip.hasFocus()) catStrip.scrollToPosition(if (catEntries.size > 1 && pos >= 1) pos + 1 else pos)   // +1: rótulo "Categorias"
    }

    /** Esconde o painel e para o vídeo (o canal atual fica guardado para quando voltar). */
    fun hide() {
        stop()
        infoJob?.cancel()
        root.visibility = View.GONE
    }

    /** Esquece tudo (troca de lista ou de perfil). */
    fun reset() {
        hide()
        items = emptyList(); adapter = null; playing = null; index = -1
    }

    /** Chame no onStart da Home. */
    fun start() {
        if (!visible || playback != null || playing == null) return
        resync()
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        playback = LivePlayback(activity, playerView, root.findViewById<SurfaceView>(R.id.mpvSurface), ui)
        handler.removeCallbacks(tick); handler.postDelayed(tick, 30_000)
        playCurrent()
    }

    /** Chame no onStop da Home. */
    fun stop() {
        handler.removeCallbacksAndMessages(null)
        playback?.release(); playback = null
        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** Voltou da tela cheia: pode ter trocado de canal lá dentro. */
    private fun resync() {
        val q = PlaybackQueue.items.getOrNull(PlaybackQueue.index) ?: return
        val qUrl = (q.payload as? StreamRef)?.url ?: return
        if (qUrl == urlOf(playing)) return
        playing = q
        index = indexOfPlaying()
        adapter?.selected = index
        if (index >= 0) list.scrollToPosition(index)
        showInfo()
    }

    // ---------- foco e teclas ----------

    /** Põe o foco no canal que está tocando (ou no primeiro da lista). */
    fun focusList() {
        list.post { focusRow(index.coerceAtLeast(0), 6) }
    }

    private fun focusRow(pos: Int, tries: Int) {
        val v = (list.layoutManager as LinearLayoutManager).findViewByPosition(pos)
        if (v != null) v.requestFocus()
        else if (tries > 0) list.postDelayed({ focusRow(pos, tries - 1) }, 40)
    }

    /** Teclas CH+/CH-. Devolve true se tratou. */
    fun onKey(keyCode: Int): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> { zap(-1); return true }
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> { zap(+1); return true }
        }
        return false
    }

    // ---------- lista ----------

    private fun urlOf(item: HomeItem?) = (item?.payload as? StreamRef)?.url

    private fun indexOfPlaying(): Int {
        val u = urlOf(playing) ?: return -1
        return items.indexOfFirst { (it.payload as? StreamRef)?.url == u }
    }

    /** A fila é o que a tela cheia usa para trocar de canal. */
    private fun syncQueue() {
        val cur = playing
        when {
            index >= 0 -> PlaybackQueue.set(items, index, repo)
            cur != null -> PlaybackQueue.set(listOf(cur), 0, repo)
        }
    }

    private fun loadSchedule(pos: Int) {
        val a = adapter ?: return
        val ref = items.getOrNull(pos)?.payload as? StreamRef
        activity.lifecycleScope.launch {
            // o limite agora derruba a chamada de rede de verdade (antes o execute() bloqueante ignorava o tempo)
            val list = if (ref == null) emptyList() else limiter.withPermit { kotlinx.coroutines.withTimeoutOrNull(20_000) { repo?.schedule(ref) } }
            if (a !== adapter) return@launch                  // a lista mudou enquanto buscava
            if (list == null) {                               // estourou o tempo: tenta de novo (até 3 vezes) se a linha ainda estiver na tela
                if (a.allowRetry(pos)) handler.postDelayed({ if (a === adapter) a.refreshRow(pos) }, 4_000)
                return@launch
            }
            a.setSchedule(pos, list)
            if (pos == index) showInfo(refreshOnly = true)
        }
    }

    private fun select(pos: Int) {
        val item = items.getOrNull(pos) ?: return
        val ref = item.payload as? StreamRef ?: return
        playing = item
        index = pos
        adapter?.selected = pos
        syncQueue()
        showInfo()
        root.findViewById<TextView>(R.id.curEngine).text = ""
        hideMessage()
        WatchHistory(activity).saveLast(0, item.copy(id = ref.url), ref.url)
        playback?.play(ref.url)
    }

    private fun playCurrent() {
        val ref = playing?.payload as? StreamRef ?: return
        hideMessage()
        root.findViewById<TextView>(R.id.curEngine).text = ""
        playback?.play(ref.url)
    }

    /** Segurar o OK no canal: ocultar ou escolher o player. */
    private fun channelMenu(pos: Int) {
        val item = items.getOrNull(pos) ?: return
        androidx.appcompat.app.AlertDialog.Builder(activity)
            .setTitle(item.title)
            .setItems(arrayOf("Ocultar este canal", "Escolher o player")) { _, which ->
                if (which == 0) {
                    HiddenStore(activity).hideChannel(item)
                    afterHide(item.title, categoryHidden = false)
                } else chooseEngine(pos)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /** Segurar o OK na categoria: ocultar a categoria inteira. */
    private fun categoryMenu(index: Int) {
        val name = catEntries.firstOrNull { it.index == index }?.name ?: return
        androidx.appcompat.app.AlertDialog.Builder(activity)
            .setTitle(name)
            .setItems(arrayOf("Ocultar esta categoria")) { _, _ ->
                handler.removeCallbacks(pickCategory)
                HiddenStore(activity).hideCategory(name)
                afterHide(name, categoryHidden = true)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun afterHide(name: String, categoryHidden: Boolean) {
        Toast.makeText(activity, "$name oculto. Para mostrar de novo: Configurações.", Toast.LENGTH_LONG).show()
        onHidden(categoryHidden)
    }

    /** O canal que estava tocando foi ocultado: para o vídeo; a lista nova escolhe outro. */
    private fun dropPlaying() {
        playback?.release(); playback = null
        infoJob?.cancel()
        playing = null; index = -1
        root.findViewById<TextView>(R.id.curName).text = ""
        applyNow(null, "")
        root.findViewById<ImageView>(R.id.curLogo).setImageDrawable(null)
    }

    /** Escolher o player só para este canal. */
    private fun chooseEngine(pos: Int) {
        val item = items.getOrNull(pos) ?: return
        val ref = item.payload as? StreamRef ?: return
        val prefs = ChannelPrefs(activity)
        val kinds = if (ChannelPrefs.mpvAvailable) listOf(EngineKind.AUTO, EngineKind.EXO, EngineKind.MPV)
                    else listOf(EngineKind.AUTO, EngineKind.EXO)
        val labels = kinds.map {
            when (it) {
                EngineKind.AUTO -> "Automático (ExoPlayer; se falhar, mpv)"
                EngineKind.EXO -> "Sempre ExoPlayer (abre mais rápido)"
                else -> "Sempre mpv (mais compatível)"
            }
        }.toTypedArray()
        androidx.appcompat.app.AlertDialog.Builder(activity)
            .setTitle("Player: ${item.title}")
            .setSingleChoiceItems(labels, kinds.indexOf(prefs.engineOf(ref.url)).coerceAtLeast(0)) { d, which ->
                prefs.setOverride(ref.url, kinds[which])
                d.dismiss()
                if (urlOf(playing) == ref.url) playCurrent()       // é o canal que está tocando: aplica já
                else Toast.makeText(activity, "Salvo para este canal.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private val ui = object : LivePlayback.Ui {
        override fun onMessage(text: String?) { if (text == null) hideMessage() else showMessage(text) }
        override fun onEngine(kind: EngineKind, note: String) {
            root.findViewById<TextView>(R.id.curEngine).text = "${kind.label} · $note"
        }
    }

    private fun zap(delta: Int) {
        val n = items.size
        if (n < 2) return
        val p = ((index.coerceAtLeast(0) + delta) % n + n) % n
        select(p)
        list.scrollToPosition(p)
    }

    // ---------- informações do canal atual ----------

    /** Programa de agora no topo: título, horário, andamento, minutos que faltam e sinopse. */
    private fun applyNow(cur: Programme?, fallback: String) {
        root.findViewById<TextView>(R.id.curProgram).text = cur?.title ?: fallback
        root.findViewById<TextView>(R.id.curTime).text =
            cur?.let { "${hm.format(it.startMs)} – ${hm.format(it.stopMs)}" } ?: ""
        root.findViewById<TextView>(R.id.curDesc).text = cur?.desc.orEmpty()
        val bar = root.findViewById<android.widget.ProgressBar>(R.id.curProgress)
        val left = root.findViewById<TextView>(R.id.curRemaining)
        if (cur != null && cur.stopMs > cur.startMs) {
            val now = System.currentTimeMillis()
            bar.progress = ((now - cur.startMs) * 100 / (cur.stopMs - cur.startMs)).toInt().coerceIn(0, 100)
            bar.visibility = View.VISIBLE
            left.text = "${((cur.stopMs - now) / 60_000L).coerceAtLeast(0)} min"
        } else {
            bar.visibility = View.INVISIBLE
            left.text = ""
        }
    }

    private fun currentOf(list: List<Programme>?): Programme? = list?.let { EpgNow.from(it)?.now }

    private fun showInfo(refreshOnly: Boolean = false) {
        val item = playing ?: return
        val cur = if (index >= 0) currentOf(adapter?.scheduleOf(index)) else null
        root.findViewById<TextView>(R.id.curName).text = item.title
        applyNow(cur, item.subtitle.ifBlank { item.title })
        if (refreshOnly) return

        val logo = root.findViewById<ImageView>(R.id.curLogo)
        if (item.imageUrl.isNullOrBlank()) logo.setImageDrawable(null) else logo.load(item.imageUrl)

        infoJob?.cancel()
        val ref = item.payload as? StreamRef ?: return
        infoJob = activity.lifecycleScope.launch {
            val prog = repo?.schedule(ref).orEmpty()
            if (playing?.payload !== ref) return@launch            // já trocou de canal
            // o canal tocando pode ainda não ter sido carregado na grade (ou nem estar nela)
            if (index >= 0 && adapter?.scheduleOf(index) == null) adapter?.setSchedule(index, prog)
            applyNow(currentOf(prog), item.subtitle.ifBlank { item.title })
        }
    }

    // ---------- tela cheia ----------

    private fun openFullscreen() {
        val item = playing ?: return
        val ref = item.payload as? StreamRef ?: return
        syncQueue()
        playback?.release(); playback = null      // a tela cheia assume; ao voltar, o onStart retoma
        activity.startActivity(VodPlayerActivity.intent(activity, item, ref.url, 0))
    }

    // ---------- mensagens ----------

    private fun showMessage(m: String) {
        root.findViewById<TextView>(R.id.liveMessage).apply { text = m; visibility = View.VISIBLE }
    }

    private fun hideMessage() { root.findViewById<View>(R.id.liveMessage).visibility = View.GONE }

}
