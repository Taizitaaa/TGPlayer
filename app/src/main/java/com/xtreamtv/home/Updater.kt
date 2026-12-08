package com.xtreamtv.home

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.xtreamtv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Atualização direto pelo app: olha a última Release do GitHub (gerada pelo Actions),
 * e se o número for maior que o instalado, baixa o APK e abre o instalador do Android.
 * O repositório precisa ser público (ou ter a Release pública).
 */
object Updater {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true).build()

    private var checkedThisRun = false

    class Release(val code: Int, val url: String, val notes: String)

    /** [manual] = o usuário pediu: avisa também quando já está atualizado ou deu erro. */
    fun check(activity: Activity, manual: Boolean = false) {
        if (!manual && checkedThisRun) return
        val repo = BuildConfig.UPDATE_REPO
        if (repo.isBlank()) {
            if (manual) toast(activity, "Atualização automática só funciona no APK gerado pelo GitHub.")
            return
        }
        checkedThisRun = true
        val owner = activity as? LifecycleOwner ?: return
        owner.lifecycleScope.launch {
            val rel = withContext(Dispatchers.IO) { latest(repo) }
            if (activity.isFinishing || activity.isDestroyed) return@launch
            when {
                rel == null -> if (manual) toast(activity, "Não consegui verificar atualizações agora.")
                rel.code > BuildConfig.VERSION_CODE -> ask(activity, rel)
                manual -> toast(activity, "Você já está na versão mais recente (${BuildConfig.VERSION_NAME}).")
            }
        }
    }

    private fun latest(repo: String): Release? = try {
        val req = Request.Builder().url("https://api.github.com/repos/$repo/releases/latest")
            .header("Accept", "application/vnd.github+json").build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return null
            val j = JSONObject(r.body?.string().orEmpty())
            val code = Regex("(\\d+)").find(j.optString("tag_name"))?.value?.toIntOrNull() ?: return null
            val assets = j.optJSONArray("assets") ?: return null
            var apk: String? = null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk", true)) { apk = a.optString("browser_download_url"); break }
            }
            if (apk == null) null else Release(code, apk, j.optString("body"))
        }
    } catch (e: Exception) { null }

    private fun ask(activity: Activity, rel: Release) {
        AlertDialog.Builder(activity)
            .setTitle("Nova versão disponível")
            .setMessage("Você tem a versão ${BuildConfig.VERSION_NAME}.\nBaixar e instalar a nova agora? Seus perfis e listas são mantidos.")
            .setPositiveButton("Atualizar") { _, _ -> download(activity, rel) }
            .setNegativeButton("Depois", null)
            .show()
    }

    private fun download(activity: Activity, rel: Release) {
        // Android 8+: o usuário precisa liberar "instalar apps desta fonte" uma vez
        if (android.os.Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            toast(activity, "Libere \"Instalar apps desconhecidos\" para o Xtream TV e tente de novo.")
            runCatching {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${activity.packageName}")))
            }
            return
        }
        val d = activity.resources.displayMetrics.density
        val title = android.widget.TextView(activity).apply {
            text = "Baixando atualização..."; textSize = 14f; letterSpacing = 0.25f
            gravity = android.view.Gravity.CENTER; setTextColor(0xFFCCCCCC.toInt())
        }
        val bar = android.widget.ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; isIndeterminate = false; progress = 0
            progressDrawable = androidx.core.content.ContextCompat.getDrawable(activity, com.xtreamtv.R.drawable.bg_update_bar)
            layoutParams = android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, (30 * d).toInt())
                .apply { topMargin = (16 * d).toInt() }
        }
        val label = android.widget.TextView(activity).apply {
            text = "Conectando…"; textSize = 13f; gravity = android.view.Gravity.CENTER
            setTextColor(0xFFB3B3B3.toInt())
            layoutParams = android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (10 * d).toInt() }
        }
        val box = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val p = (28 * d).toInt(); setPadding(p, (24 * d).toInt(), p, (22 * d).toInt())
            minimumWidth = (420 * d).toInt()
            addView(title); addView(bar); addView(label)
        }
        val dialog = AlertDialog.Builder(activity).setView(box).setCancelable(false).show()
        fun mb(b: Long) = String.format(java.util.Locale.US, "%.1f", b / 1048576.0).replace('.', ',')
        (activity as LifecycleOwner).lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) {
                try {
                    val dir = File(activity.cacheDir, "updates").apply { deleteRecursively(); mkdirs() }
                    val out = File(dir, "XtreamTV.apk")
                    http.newCall(Request.Builder().url(rel.url).build()).execute().use { r ->
                        if (!r.isSuccessful) return@withContext null
                        val body = r.body ?: return@withContext null
                        val total = body.contentLength()
                        var done = 0L; var last = -1
                        body.byteStream().use { input ->
                            out.outputStream().use { o ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val n = input.read(buf); if (n < 0) break
                                    o.write(buf, 0, n); done += n
                                    if (total > 0) {
                                        val pct = (done * 100 / total).toInt()
                                        if (pct != last) {
                                            last = pct
                                            activity.runOnUiThread {
                                                bar.progress = pct
                                                label.text = "$pct%   ·   ${mb(done)} de ${mb(total)} MB"
                                            }
                                        }
                                    } else if (done / 262144 != (done - n) / 262144) {      // tamanho desconhecido: só mostra quanto já veio
                                        activity.runOnUiThread { label.text = "${mb(done)} MB baixados"; bar.progress = ((done / 262144) % 100).toInt() }
                                    }
                                }
                            }
                        }
                        if (total > 0 && done != total) return@withContext null      // download incompleto
                    }
                    out
                } catch (e: Exception) { null }
            }
            if (file == null) { dialog.dismiss(); toast(activity, "Falha ao baixar a atualização."); return@launch }
            bar.progress = 100; label.text = "Preparando a instalação…"; title.text = "Instalando..." 
            install(activity, file)
            dialog.dismiss()
        }
    }

    /** Instala pelo PackageInstaller: se falhar, o [InstallResultReceiver] mostra o motivo real. */
    private fun install(activity: Activity, apk: File) {
        try {
            val ctx = activity.applicationContext
            val installer = ctx.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setSize(apk.length())
            val id = installer.createSession(params)
            installer.openSession(id).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("XtreamTV.apk", 0, apk.length()).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (android.os.Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val pi = PendingIntent.getBroadcast(
                    ctx, id, Intent(ctx, InstallResultReceiver::class.java), flags
                )
                session.commit(pi.intentSender)
            }
        } catch (e: Exception) {
            installViaIntent(activity, apk)          // plano B: instalador clássico
        }
    }

    private fun installViaIntent(activity: Activity, apk: File) {
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", apk)
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try { activity.startActivity(i) }
        catch (e: Exception) { toast(activity, "Este aparelho não abriu o instalador.") }
    }

    private fun toast(a: Activity, msg: String) = Toast.makeText(a, msg, Toast.LENGTH_LONG).show()
}
