package com.xtreamtv.home

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.xtreamtv.R

/**
 * Player de Ao Vivo, Filmes e Episódios, com retomada e histórico.
 * Abra com [VodPlayerActivity.intent].
 */
@OptIn(UnstableApi::class)
class VodPlayerActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var history: WatchHistory
    private lateinit var item: HomeItem
    private lateinit var url: String
    private var tab = 0
    private var startMs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_vod_player)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        history = WatchHistory(this)
        url = intent.getStringExtra(EXTRA_URL).orEmpty()
        tab = intent.getIntExtra(EXTRA_TAB, 0)
        startMs = if (savedInstanceState?.containsKey("pos") == true) savedInstanceState.getLong("pos")
                  else intent.getLongExtra(EXTRA_START_MS, 0L)
        item = HomeItem(
            id = url,                                   // chave do histórico: um item por URL
            title = intent.getStringExtra(EXTRA_TITLE).orEmpty(),
            subtitle = intent.getStringExtra(EXTRA_SUB).orEmpty(),
            imageUrl = intent.getStringExtra(EXTRA_IMAGE),
            isSeries = intent.getBooleanExtra(EXTRA_SERIES, false)
        )
        playerView = findViewById(R.id.player)
        // Ao Vivo não tem barra de busca
        playerView.useController = tab != 0
    }

    override fun onStart() {
        super.onStart()
        if (url.isBlank()) { showError("Endereço de reprodução inválido."); return }

        val cfg = SourceStore(this).load()
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(cfg?.userAgent?.ifBlank { null } ?: "Mozilla/5.0")
            .setAllowCrossProtocolRedirects(true)
        val p = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(http))
            .build()
        player = p
        playerView.player = p
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                showError("Não foi possível reproduzir.\n${error.errorCodeName}")
            }
        })
        p.setMediaItem(MediaItem.fromUri(url))
        if (startMs > 0) p.seekTo(startMs)
        p.prepare()
        p.playWhenReady = true
    }

    override fun onStop() {
        saveProgress()
        playerView.player = null
        player?.release()
        player = null
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong("pos", player?.currentPosition ?: startMs)
    }

    private fun saveProgress() {
        val p = player ?: return
        if (tab == 0) return                              // Ao Vivo não entra no histórico
        val dur = p.duration
        if (dur <= 0) return
        startMs = p.currentPosition
        history.save(tab, item, url, p.currentPosition, dur)
    }

    private fun showError(msg: String) {
        findViewById<TextView>(R.id.txtError).apply { text = msg; visibility = View.VISIBLE }
    }

    // Teclas de mídia e D-pad: OK mostra os controles; esquerda/direita pulam 10s em VOD.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val p = player
        if (p != null && tab != 0 && !playerView.isControllerFullyVisible) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { p.seekTo((p.currentPosition - 10_000).coerceAtLeast(0)); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { p.seekTo(p.currentPosition + 10_000); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { playerView.showController(); return true }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_TITLE = "title"
        const val EXTRA_SUB = "sub"
        const val EXTRA_IMAGE = "image"
        const val EXTRA_SERIES = "series"
        const val EXTRA_TAB = "tab"
        const val EXTRA_START_MS = "start_ms"

        fun intent(ctx: Context, item: HomeItem, url: String, tab: Int, startMs: Long = 0L) =
            Intent(ctx, VodPlayerActivity::class.java)
                .putExtra(EXTRA_URL, url).putExtra(EXTRA_TITLE, item.title)
                .putExtra(EXTRA_SUB, item.subtitle).putExtra(EXTRA_IMAGE, item.imageUrl)
                .putExtra(EXTRA_SERIES, item.isSeries).putExtra(EXTRA_TAB, tab)
                .putExtra(EXTRA_START_MS, startMs)
    }
}
