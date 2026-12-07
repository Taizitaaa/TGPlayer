package com.xtreamtv.home

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import fi.iki.elonen.NanoHTTPD
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom

/**
 * Mini servidor HTTP que roda na TV enquanto a aba "QR Code" está aberta.
 * O celular (na mesma rede) abre o link do QR Code, preenche o formulário e envia a lista.
 * [onSubmit] valida/salva e devolve null se deu certo ou a mensagem de erro.
 */
class SourceServer(private val onSubmit: (SourceConfig) -> String?) : NanoHTTPD(0) {

    /** Código aleatório no link: impede que outro aparelho da rede envie dados sem ler o QR. */
    private val token: String = SecureRandom().let { r ->
        val chars = "abcdefghijkmnpqrstuvwxyz23456789"
        (1..8).map { chars[r.nextInt(chars.length)] }.joinToString("")
    }

    /** Endereço que vai dentro do QR Code (null se a TV não tem rede local). */
    fun url(): String? {
        val ip = localIp() ?: return null
        return "http://$ip:$listeningPort/?t=$token"
    }

    override fun serve(session: IHTTPSession): Response {
        if (session.method == Method.POST) {
            try { session.parseBody(HashMap()) } catch (e: Exception) {
                return html(page("Erro", "Não foi possível ler os dados enviados."))
            }
        }
        val p = session.parameters.mapValues { it.value.firstOrNull().orEmpty() }
        if (p["t"] != token) {
            return html(page("Link expirado", "Aponte a câmera para o QR Code da TV novamente."), Response.Status.FORBIDDEN)
        }
        if (session.uri == "/save" && session.method == Method.POST) {
            val tmdb = p["tmdb"].orEmpty().trim()
            if (tmdb != Tmdb.key) {
                if (tmdb.isNotEmpty() && Tmdb.check(tmdb) == false)
                    return html(page("Não deu certo", "A chave do TMDB não foi aceita.<br><br><a href=\"javascript:history.back()\">← Voltar e corrigir</a>"))
                Tmdb.key = tmdb
            }
            val cfg = SourceConfig(
                type = if (p["type"] == "m3u") SourceType.M3U_URL else SourceType.XTREAM,
                server = p["server"].orEmpty().trim(),
                user = p["user"].orEmpty().trim(),
                pass = p["pass"].orEmpty().trim(),
                m3uUrl = p["m3u"].orEmpty().trim(),
                userAgent = p["ua"].orEmpty().trim(),
                useHls = p["hls"] == "1"
            )
            val error = try { onSubmit(cfg) } catch (e: Exception) { "Erro: ${e.message}" }
            return if (error == null)
                html(page("Pronto!", "Lista enviada. Pode voltar para a TV — ela já está carregando."))
            else
                html(page("Não deu certo", esc(error) + "<br><br><a href=\"javascript:history.back()\">← Voltar e corrigir</a>"))
        }
        return html(form())
    }

    private fun html(body: String, status: Response.IStatus = Response.Status.OK) =
        newFixedLengthResponse(status, "text/html; charset=utf-8", body)

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private val css = """
        body{margin:0;padding:20px;background:#0b1220;color:#e8eef7;font-family:system-ui,sans-serif}
        h1{font-size:20px;margin:0 0 4px} p{color:#9aa7b6;font-size:14px;margin:0 0 16px}
        label{display:block;font-size:13px;color:#9aa7b6;margin:14px 0 4px}
        input,select{width:100%;box-sizing:border-box;padding:12px;font-size:16px;border-radius:10px;
            border:1px solid #2b3a52;background:#141e30;color:#e8eef7}
        input[type=checkbox]{width:auto;margin-right:8px}
        .chk{display:flex;align-items:center;margin-top:14px;font-size:14px}
        button{width:100%;margin-top:22px;padding:14px;font-size:17px;font-weight:bold;border:0;
            border-radius:999px;background:#1fb6ff;color:#04121f}
        a{color:#1fb6ff}
    """.trimIndent()

    private fun page(title: String, msg: String) = """
        <!doctype html><html lang="pt-BR"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1"><title>Xtream TV</title>
        <style>$css</style></head><body><h1>$title</h1><p>$msg</p></body></html>
    """.trimIndent()

    private fun form() = """
        <!doctype html><html lang="pt-BR"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1"><title>Xtream TV</title>
        <style>$css</style></head><body>
        <h1>Xtream TV</h1><p>Envie a sua lista para a TV.</p>
        <form method="post" action="/save?t=$token" onsubmit="this.querySelector('button').textContent='Verificando…'">
          <label>Tipo de lista</label>
          <select name="type" id="type" onchange="sw()">
            <option value="xtream">Xtream Codes (servidor, usuário e senha)</option>
            <option value="m3u">Link M3U</option>
          </select>
          <div id="x">
            <label>Servidor</label>
            <input name="server" placeholder="http://servidor.com:8080" inputmode="url" autocapitalize="none" autocorrect="off">
            <label>Usuário</label>
            <input name="user" autocapitalize="none" autocorrect="off">
            <label>Senha</label>
            <input name="pass" type="password" autocapitalize="none" autocorrect="off">
          </div>
          <div id="m" style="display:none">
            <label>URL da playlist (.m3u / .m3u8)</label>
            <input name="m3u" placeholder="http://..." inputmode="url" autocapitalize="none" autocorrect="off">
          </div>
          <label>User-Agent (opcional)</label>
          <input name="ua" autocapitalize="none" autocorrect="off">
          <label>Chave do TMDB (opcional)</label>
          <input name="tmdb" value="${esc(Tmdb.key)}" autocapitalize="none" autocorrect="off">
          <p style="margin-top:6px;font-size:12px">Mostra trailer, sinopse e temporadas quando a lista não traz. Chave grátis em themoviedb.org.</p>
          <label class="chk"><input type="checkbox" name="hls" value="1">Usar HLS (m3u8) em vez de MPEG-TS</label>
          <button type="submit">Enviar para a TV</button>
        </form>
        <script>
          function sw(){var m=document.getElementById('type').value=='m3u';
            document.getElementById('x').style.display=m?'none':'block';
            document.getElementById('m').style.display=m?'block':'none';}
        </script></body></html>
    """.trimIndent()

    private fun localIp(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
            ?.hostAddress
    }.getOrNull()
}

/** Gera o bitmap do QR Code (preto sobre branco, com margem). */
object QrCode {
    fun bitmap(text: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
        val px = IntArray(size * size) { i -> if (m.get(i % size, i / size)) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }
}
