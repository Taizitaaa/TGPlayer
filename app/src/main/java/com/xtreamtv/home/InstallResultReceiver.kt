package com.xtreamtv.home

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.widget.Toast

/** Recebe o resultado da instalação feita pelo [Updater] e mostra o motivo real quando falha. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // o Android pede a confirmação do usuário ("Deseja instalar?")
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try { ctx.startActivity(confirm) } catch (e: Exception) { toast(ctx, "Não consegui abrir o instalador.") }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> toast(ctx, "Não instalou: " + reason(status) + if (detail.isBlank()) "" else "\n($detail)")
        }
    }

    private fun reason(status: Int) = when (status) {
        PackageInstaller.STATUS_FAILURE_CONFLICT ->
            "conflito com o app instalado (assinatura diferente ou versão mais antiga). Desinstale o Xtream TV e instale de novo."
        PackageInstaller.STATUS_FAILURE_STORAGE -> "sem espaço no aparelho. Libere espaço e tente de novo."
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "o APK não é compatível com este aparelho."
        PackageInstaller.STATUS_FAILURE_INVALID -> "o APK está inválido ou corrompido. Tente baixar de novo."
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "a instalação foi bloqueada pelo aparelho."
        PackageInstaller.STATUS_FAILURE_ABORTED -> "a instalação foi cancelada."
        else -> "erro desconhecido."
    }

    private fun toast(c: Context, m: String) = Toast.makeText(c, m, Toast.LENGTH_LONG).show()
}
