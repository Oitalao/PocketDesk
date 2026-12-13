package br.italo.pocketdesk

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Um programa do computador; caminho = comando da janela Executar do Windows (Win+R). */
data class Programa(val nome: String, val caminho: String) {
    val areaDeTrabalho get() = caminho.isBlank()
}

data class Computador(
    val id: String = UUID.randomUUID().toString(),
    var nome: String = "",
    var endereco: String = "",
    var usuario: String = "",
    var senhaCifrada: String = "",
    /** 0 = automático; senão, porcentagem de escala do Windows (100 a 500). */
    var escala: Int = 0,
    /** Chave da ponte do token (64 dígitos hexadecimais), cifrada como a senha; vazia = sem ponte. */
    var tokenCifrado: String = "",
    val programas: MutableList<Programa> = programasPadrao(),
)

fun programasPadrao() = mutableListOf(
    Programa("Firefox", "firefox"),
    Programa("Arquivos", "explorer"),
)

object Dados {
    /** Arquivo de preferências: tem o nome da última parte do applicationId, desde a primeira
     *  versão. Não mudar: os computadores cadastrados e os certificados aceitos estão nele. */
    private val PREFS = BuildConfig.APPLICATION_ID.substringAfterLast('.')
    private const val CHAVE = "computadores"

    fun lista(ctx: Context): MutableList<Computador> {
        val texto = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(CHAVE, null)
            ?: return mutableListOf()
        // Lista corrompida não pode derrubar o app em toda abertura: começa vazia.
        return try { ler(texto) } catch (e: Exception) { mutableListOf() }
    }

    private fun ler(texto: String): MutableList<Computador> {
        val arr = JSONArray(texto)
        return MutableList(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            val progs = o.optJSONArray("programas")
            Computador(
                id = o.getString("id"),
                nome = o.optString("nome"),
                endereco = o.optString("endereco"),
                usuario = o.optString("usuario"),
                senhaCifrada = o.optString("senha"),
                escala = o.optInt("escala", 0),
                tokenCifrado = o.optString("token"),
                programas = if (progs == null) programasPadrao() else MutableList(progs.length()) { j ->
                    val p = progs.getJSONObject(j)
                    Programa(p.getString("nome"), p.optString("caminho"))
                },
            )
        }
    }

    fun salvar(ctx: Context, lista: List<Computador>) {
        val arr = JSONArray()
        for (c in lista) {
            val progs = JSONArray()
            c.programas.forEach { progs.put(JSONObject().put("nome", it.nome).put("caminho", it.caminho)) }
            arr.put(
                JSONObject().put("id", c.id).put("nome", c.nome).put("endereco", c.endereco)
                    .put("usuario", c.usuario).put("senha", c.senhaCifrada).put("escala", c.escala)
                    .put("token", c.tokenCifrado).put("programas", progs)
            )
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(CHAVE, arr.toString()).apply()
    }

    fun achar(ctx: Context, id: String?): Computador? = lista(ctx).firstOrNull { it.id == id }

    fun atualizar(ctx: Context, c: Computador) {
        val l = lista(ctx)
        val i = l.indexOfFirst { it.id == c.id }
        if (i >= 0) l[i] = c else l.add(c)
        salvar(ctx, l)
    }

    fun apagar(ctx: Context, id: String) {
        val l = lista(ctx)
        val c = l.firstOrNull { it.id == id }
        val resto = l.filterNot { it.id == id }
        salvar(ctx, resto)
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val e = prefs.edit().remove("linux:$id")
        // Certificado guardado do endereço, se nenhum outro computador da lista usa o mesmo endereço.
        if (c != null && resto.none { it.endereco == c.endereco })
            prefs.all.keys.filter { it.startsWith("cert:${c.endereco}:") }.forEach { e.remove(it) }
        e.apply()
    }

    /** Resultado do último teste do ajudante neste computador (true = Linux); null = nunca testado. */
    fun linux(ctx: Context, id: String): Boolean? {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return if (p.contains("linux:$id")) p.getBoolean("linux:$id", false) else null
    }

    fun guardarLinux(ctx: Context, id: String, linux: Boolean) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("linux:$id", linux).apply()

    /** Impressão digital do certificado aceito na primeira conexão (endereço:porta → digital). */
    fun certificado(ctx: Context, chave: String): String? =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("cert:$chave", null)

    fun guardarCertificado(ctx: Context, chave: String, digital: String) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("cert:$chave", digital).apply()

    fun esquecerCertificado(ctx: Context, chave: String) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("cert:$chave").apply()
}

/** Senhas guardadas cifradas com uma chave do Android Keystore (não sai do aparelho). */
object Cofre {
    /** Chave do Keystore: o mesmo nome desde a primeira versão (última parte do applicationId +
     *  "-senhas"). Não mudar: as senhas guardadas só abrem com ela. */
    private val APELIDO = BuildConfig.APPLICATION_ID.substringAfterLast('.') + "-senhas"

    private fun chave(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(APELIDO, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(APELIDO, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    fun fechar(texto: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, chave())
        val dados = c.iv + c.doFinal(texto.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(dados, Base64.NO_WRAP)
    }

    fun abrir(cifrado: String): String {
        if (cifrado.isEmpty()) return ""
        val dados = Base64.decode(cifrado, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, chave(), GCMParameterSpec(128, dados, 0, 12))
        return String(c.doFinal(dados, 12, dados.size - 12), Charsets.UTF_8)
    }
}
