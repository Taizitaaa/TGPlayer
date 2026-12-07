package com.xtreamtv.home

import android.app.Activity
import android.content.Intent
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
                manual -> toast(activity, "Você já está na versão mais recente (${BuildConfig.VERSION_CODE}).")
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
            .setMessage("Versão ${rel.code} (você tem a ${BuildConfig.VERSION_CODE}).\nBaixar e instalar agora? Seus perfis e listas são mantidos.")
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
        val dialog = AlertDialog.Builder(activity).setTitle("Baixando atualização")
            .setMessage("0%").setCancelable(false).show()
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
                                        if (pct != last) { last = pct; activity.runOnUiThread { dialog.setMessage("$pct%") } }
                                    }
                                }
                            }
                        }
                    }
                    out
                } catch (e: Exception) { null }
            }
            dialog.dismiss()
            if (file == null) { toast(activity, "Falha ao baixar a atualização."); return@launch }
            install(activity, file)
        }
    }

    private fun install(activity: Activity, apk: File) {
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", apk)
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try { activity.startActivity(i) }
        catch (e: Exception) { toast(activity, "Este aparelho não abriu o instalador.") }
    }

    private fun toast(a: Activity, msg: String) = Toast.makeText(a, msg, Toast.LENGTH_LONG).show()
}
