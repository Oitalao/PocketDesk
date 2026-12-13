package br.italo.pocketdesk

import android.app.Activity
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.widget.Toast

/**
 * Antes de abrir um computador pela lista, confirma que é o dono do celular: digital/rosto
 * (biometria forte) ou, na falta dela, o PIN/padrão/senha do próprio celular. Celular sem
 * nenhuma trava: avisa e deixa conectar.
 *
 * A liberação vale enquanto a tela da sessão daquele computador existir (reconexão automática,
 * "Tentar de novo", tamanho das letras e voltar do segundo plano não pedem de novo). Fica só na
 * memória: se o Android fechar o app, pede outra vez.
 */
object Acesso {
    private val liberados = mutableSetOf<String>()

    fun liberado(id: String) = synchronized(liberados) { id in liberados }
    fun liberar(id: String) = synchronized(liberados) { liberados.add(id) }
    fun revogar(id: String) = synchronized(liberados) { liberados.remove(id) }

    fun pedir(a: Activity, id: String, nome: String, ok: () -> Unit, desistiu: () -> Unit) {
        val bm = a.getSystemService(BiometricManager::class.java)
        val km = a.getSystemService(KeyguardManager::class.java)
        val podeBio = bm != null && bm.canAuthenticate(BIOMETRIC_STRONG or DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS
        val temTrava = km?.isDeviceSecure == true
        val tipos = when {
            podeBio -> BIOMETRIC_STRONG or DEVICE_CREDENTIAL
            temTrava -> DEVICE_CREDENTIAL
            else -> 0
        }
        if (tipos == 0) {
            Ui.dialogo(a).setTitle("Celular sem bloqueio de tela")
                .setMessage("Este celular não tem PIN, padrão, senha nem digital. Quem pegar o celular consegue abrir o $nome sem senha nenhuma.\n\nRecomendado: ligue o bloqueio de tela nas Configurações do celular.")
                .setPositiveButton("Conectar mesmo assim") { _, _ -> liberar(id); ok() }
                .setNegativeButton("Cancelar") { _, _ -> desistiu() }
                .setOnCancelListener { desistiu() }
                .show()
            return
        }
        val prompt = BiometricPrompt.Builder(a)
            .setTitle("Abrir o $nome")
            .setSubtitle("Confirme que é você")
            .setAllowedAuthenticators(tipos)
            .setConfirmationRequired(false)
            .build()
        prompt.authenticate(CancellationSignal(), a.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                liberar(id); ok()
            }

            override fun onAuthenticationError(codigo: Int, texto: CharSequence) {
                // Cancelar/voltar não precisa de aviso; o resto (muitas tentativas etc.) explica.
                if (codigo != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED && codigo != BiometricPrompt.BIOMETRIC_ERROR_CANCELED)
                    Toast.makeText(a, "Não confirmou: $texto", Toast.LENGTH_LONG).show()
                desistiu()
            }
        })
    }
}
