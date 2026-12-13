package br.italo.pocketdesk

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder

/**
 * Serviço em primeiro plano enquanto há sessão aberta. Sem ele, o Android congela o app
 * quando você troca de aplicativo, e a conexão com o computador cai.
 *
 * Também segura o Wi-Fi em modo de alto desempenho (WifiLock) enquanto a sessão está aberta:
 * sem isso, o rádio entra em economia de energia de vez em quando mesmo com o app em primeiro
 * plano, o FreeRDP não tolera o soluço de rede e aborta a conexão (visto no log do Windows como
 * "código de razão 2147500036" = E_ABORT) — a sessão reconecta sozinha, mas cada reconexão
 * reinicia os canais do RDP, inclusive o do cartão inteligente, que nunca chega a estabilizar.
 */
class Mantem : Service() {
    private var wifiLock: WifiManager.WifiLock? = null

    companion object {
        private const val CANAL = "sessao"
        private const val EXTRA_NOME = "nome"

        /** O serviço já está de pé (startForeground feito e ainda não destruído). */
        @Volatile var ativo = false
            private set

        fun ligar(ctx: Context, nome: String) {
            // Reconexão automática chama "conectou" de novo, às vezes com o app em segundo plano:
            // startForegroundService ali lança ForegroundServiceStartNotAllowedException.
            if (ativo) return
            try {
                ctx.startForegroundService(Intent(ctx, Mantem::class.java).putExtra(EXTRA_NOME, nome))
            } catch (e: Exception) {
                android.util.Log.w("PocketDesk", "serviço da sessão não subiu: $e")
            }
        }

        fun desligar(ctx: Context) {
            ativo = false
            ctx.stopService(Intent(ctx, Mantem::class.java))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CANAL, "Sessão aberta", NotificationManager.IMPORTANCE_LOW))
        val nome = intent?.getStringExtra(EXTRA_NOME) ?: "computador"
        val voltar = PendingIntent.getActivity(
            this, 0,
            Intent(this, SessaoActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(this, CANAL)
            .setSmallIcon(R.drawable.icone_mono) // barra de status: só a forma, o Android pinta
            .setContentTitle("Conectado ao $nome")
            .setContentText("Toque para voltar à sessão")
            .setContentIntent(voltar)
            .setOngoing(true)
            .build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        ativo = true

        if (wifiLock == null) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "pocketdesk:sessao").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        ativo = false
        wifiLock?.let { if (it.isHeld) it.release() }
        wifiLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
