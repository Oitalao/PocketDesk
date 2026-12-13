package br.italo.pocketdesk

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Procura versão nova do PocketDesk no GitHub (último lançamento publicado). Só pede a versão: não
 * manda nada do aparelho nem de quem usa (User-Agent genérico, sem cookies). No máximo uma consulta
 * a cada 12 horas; sem internet ou com erro, fica quieto e tenta de novo depois.
 */
object Atualizacao {
    private const val API = "https://api.github.com/repos/Oitalao/PocketDesk/releases/latest"
    private const val DOWNLOAD = "https://github.com/Oitalao/PocketDesk/releases/latest/download/PocketDesk.apk"
    private const val PREFS = "atualizacao"
    private const val INTERVALO_MS = 12 * 60 * 60 * 1000L

    /** Versão nova conhecida (consulta a rede só se a última consulta tiver mais de 12 h), ou null. Fora da tela. */
    fun procurar(ctx: Context): String? {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val agora = System.currentTimeMillis()
        if (agora - p.getLong("consulta", 0) >= INTERVALO_MS) {
            val v = try { ultima() } catch (e: Exception) { null }
            if (v != null) p.edit().putLong("consulta", agora).putString("ultima", v).apply()
        }
        return p.getString("ultima", null)?.takeIf { maisNova(it, BuildConfig.VERSION_NAME) }
    }

    /** Avisa no máximo uma vez a cada 12 h por versão; devolve true se é hora de avisar (e marca). */
    fun avisar(ctx: Context, versao: String): Boolean {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val agora = System.currentTimeMillis()
        if (p.getString("avisada", null) == versao && agora - p.getLong("avisadaEm", 0) < INTERVALO_MS) return false
        p.edit().putString("avisada", versao).putLong("avisadaEm", agora).apply()
        return true
    }

    /** Abre o download do APK novo no navegador; o Android pergunta se quer instalar. */
    fun baixar(a: Activity) {
        try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(DOWNLOAD))) } catch (e: Exception) { }
    }

    private fun ultima(): String? {
        val c = URL(API).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 10_000
            c.useCaches = false
            c.setRequestProperty("User-Agent", "PocketDesk-update-check")
            c.setRequestProperty("Accept", "application/vnd.github+json")
            if (c.responseCode != 200) return null
            val corpo = c.inputStream.bufferedReader().use { it.readText() }
            return JSONObject(corpo).optString("tag_name").trim().removePrefix("v").ifEmpty { null }
        } finally {
            c.disconnect()
        }
    }

    /** "1.10.1" é mais nova que "1.9"; compara número a número (o que vem depois de "-" é ignorado). */
    fun maisNova(candidata: String, atual: String): Boolean {
        fun partes(v: String) = v.substringBefore('-').split('.').map { it.trim().toIntOrNull() ?: 0 }
        val a = partes(candidata)
        val b = partes(atual)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}
