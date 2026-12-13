package br.italo.pocketdesk

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast

/** Tela inicial: os computadores. Toque conecta; toque longo edita. */
class MainActivity : Activity() {
    private lateinit var lista: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val p = Ui.dp(this, 20)
        lista = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val raiz = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(p, p * 2, p, p)
            addView(Ui.texto(this@MainActivity, "PocketDesk", 30f, negrito = true))
            addView(Ui.texto(this@MainActivity, "Seus computadores no celular", 15f, Ui.TEXTO_FRACO).apply {
                setPadding(0, 0, 0, p)
            })
            addView(lista)
            addView(Ui.botao(this@MainActivity, "+  Adicionar computador", Ui.AZUL) { editar(null) }.apply {
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = p }
            })
        }
        setContentView(ScrollView(this).apply { addView(raiz) })
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        guardarTokenEmbutido()
    }

    /** Build pessoal com a chave do token embutida: passa a chave para os computadores cadastrados,
     *  para ela continuar valendo depois de atualizar para o build público (que não traz chave). */
    private fun guardarTokenEmbutido() {
        val k = BuildConfig.TOKEN_SEGREDO
        if (k.length < 32) return
        try {
            val cifrado = Cofre.fechar(k)
            for (c in Dados.lista(this)) if (c.tokenCifrado.isEmpty()) { c.tokenCifrado = cifrado; Dados.atualizar(this, c) }
        } catch (e: Exception) { }
    }

    /** Procura versão nova no GitHub (no máximo a cada 12 h, sem mandar dado nenhum) e oferece atualizar. */
    private fun procurarAtualizacao() {
        Thread {
            val nova = Atualizacao.procurar(this) ?: return@Thread
            runOnUiThread {
                if (isFinishing || isDestroyed || !Atualizacao.avisar(this, nova)) return@runOnUiThread
                Ui.dialogo(this).setTitle("Versão nova do PocketDesk")
                    .setMessage("Há uma versão nova: $nova (você tem a ${BuildConfig.VERSION_NAME}).\n\nToque em \"Atualizar\" para baixar. Quando o download terminar, abra o arquivo e toque em \"Instalar\". Seus computadores e senhas continuam guardados.")
                    .setPositiveButton("Atualizar") { _, _ -> Atualizacao.baixar(this) }
                    .setNegativeButton("Agora não", null)
                    .show()
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        montar()
        procurarAtualizacao()
    }

    private fun montar() {
        lista.removeAllViews()
        val comps = Dados.lista(this)
        if (comps.isEmpty()) {
            lista.addView(Ui.texto(this, "Nenhum computador ainda. Toque em \"Adicionar computador\".", 16f, Ui.TEXTO_FRACO))
        }
        for (c in comps) {
            val p = Ui.dp(this, 18)
            val cartao = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(p, p, p, p)
                background = Ui.fundoArredondado(Ui.CARTAO, Ui.dp(this@MainActivity, 18).toFloat())
                addView(Ui.texto(this@MainActivity, c.nome, 21f, negrito = true))
                addView(Ui.texto(this@MainActivity, c.endereco, 14f, Ui.TEXTO_FRACO))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(this@MainActivity, 12) }
                setOnClickListener { conectar(c, null) }
                setOnLongClickListener { opcoes(c); true }
            }
            lista.addView(cartao)
        }
    }

    private fun conectar(c: Computador, programa: Programa?) {
        // Digital/rosto (ou o PIN do celular) antes de abrir; a sessão em andamento não pede de novo.
        Acesso.pedir(this, c.id, c.nome, ok = {
            startActivity(Intent(this, SessaoActivity::class.java).apply {
                putExtra(SessaoActivity.EXTRA_COMPUTADOR, c.id)
                programa?.let { putExtra(SessaoActivity.EXTRA_PROGRAMA, it.caminho) }
            })
        }, desistiu = {})
    }

    private fun opcoes(c: Computador) {
        val itens = arrayOf("Abrir já com um programa", "Editar", "Programas do menu", "Apagar")
        Ui.dialogo(this).setTitle(c.nome).setItems(itens) { _, i ->
            when (i) {
                0 -> escolherPrograma(c)
                1 -> editar(c)
                2 -> editarProgramas(c)
                3 -> Ui.dialogo(this).setTitle("Apagar ${c.nome}?")
                    .setPositiveButton("Apagar") { _, _ -> Dados.apagar(this, c.id); montar() }
                    .setNegativeButton("Cancelar", null).show()
            }
        }.show()
    }

    private fun escolherPrograma(c: Computador) {
        val progs = c.programas.filterNot { it.areaDeTrabalho }
        Ui.dialogo(this).setTitle("Abrir").setItems(progs.map { it.nome }.toTypedArray()) { _, i ->
            conectar(c, progs[i])
        }.show()
    }

    private fun editar(existente: Computador?) {
        val c = existente ?: Computador()
        val nome = Ui.campo(this, "Nome (ex.: Notebook)", c.nome)
        val end = Ui.campo(this, "Endereço no Tailscale (ex.: 100.101.102.103)", c.endereco)
        val usu = Ui.campo(this, "Usuário (Windows com conta Microsoft: o e-mail)", c.usuario)
        val senha = Ui.campo(this, if (existente == null) "Senha do computador" else "Senha (em branco = manter)", "", senha = true)
        val token = Ui.campo(this, if (c.tokenCifrado.isEmpty()) "Chave do token (opcional)" else "Chave do token (em branco = manter)", "", senha = true)
        val valores = Escalas.opcoes(c.escala)
        val escalas = valores.map { Escalas.nome(it) }.toTypedArray()
        var escolhida = Escalas.indice(c.escala).coerceAtLeast(0)
        val tamanho = Ui.texto(this, "", 16f).apply {
            val p = Ui.dp(this@MainActivity, 12)
            setPadding(0, p, 0, p)
        }
        fun mostrar() { tamanho.text = "Tamanho das letras: ${escalas[escolhida]}  ›" }
        mostrar()
        tamanho.setOnClickListener {
            Ui.dialogo(this).setTitle("Tamanho das letras").setSingleChoiceItems(escalas, escolhida) { d, i ->
                escolhida = i; mostrar(); d.dismiss()
            }.show()
        }
        Ui.dialogo(this)
            .setTitle(if (existente == null) "Adicionar computador" else "Editar ${c.nome}")
            .setView(ScrollView(this).apply { addView(Ui.coluna(this@MainActivity, nome, end, usu, senha, tamanho, token)) })
            .setPositiveButton("Salvar") { _, _ ->
                c.nome = nome.text.toString().trim().ifEmpty { "Computador" }
                c.endereco = end.text.toString().trim()
                c.usuario = usu.text.toString().trim()
                c.escala = valores[escolhida]
                val s = senha.text.toString()
                if (s.isNotEmpty()) {
                    // Falha no Keystore do Android não pode fechar o app.
                    try { c.senhaCifrada = Cofre.fechar(s) } catch (e: Exception) {
                        Toast.makeText(this, "Não deu para guardar a senha. Tente de novo.", Toast.LENGTH_LONG).show()
                        return@setPositiveButton
                    }
                }
                val k = token.text.toString().trim().replace(" ", "")
                if (k == "-") c.tokenCifrado = ""
                else if (k.isNotEmpty()) {
                    if (k.length != 64 || k.any { it !in "0123456789abcdefABCDEF" }) {
                        Toast.makeText(this, "A chave do token tem 64 letras e números (0-9, a-f). Confira e tente de novo.", Toast.LENGTH_LONG).show()
                        return@setPositiveButton
                    }
                    try { c.tokenCifrado = Cofre.fechar(k.lowercase()) } catch (e: Exception) {
                        Toast.makeText(this, "Não deu para guardar a chave do token. Tente de novo.", Toast.LENGTH_LONG).show()
                        return@setPositiveButton
                    }
                }
                if (c.endereco.isEmpty() || c.usuario.isEmpty()) {
                    Toast.makeText(this, "Faltou o endereço ou o usuário.", Toast.LENGTH_LONG).show()
                }
                Dados.atualizar(this, c)
                montar()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun editarProgramas(c: Computador) {
        val nomes = c.programas.filterNot { it.areaDeTrabalho }
        val itens = nomes.map { "${it.nome}   (${it.caminho})" } + "+  Adicionar programa"
        Ui.dialogo(this).setTitle("Programas do menu").setItems(itens.toTypedArray()) { _, i ->
            if (i == nomes.size) {
                val nome = Ui.campo(this, "Nome (ex.: Word)", "")
                val cmd = Ui.campo(this, "Comando (ex.: firefox, winword, nemo)", "")
                Ui.dialogo(this).setTitle("Adicionar programa")
                    .setView(Ui.coluna(this, nome, cmd))
                    .setPositiveButton("Salvar") { _, _ ->
                        val n = nome.text.toString().trim(); val k = cmd.text.toString().trim()
                        if (n.isNotEmpty() && k.isNotEmpty()) { c.programas.add(Programa(n, k)); Dados.atualizar(this, c) }
                    }.setNegativeButton("Cancelar", null).show()
            } else {
                val prog = nomes[i]
                Ui.dialogo(this).setTitle("Tirar ${prog.nome} do menu?")
                    .setPositiveButton("Tirar") { _, _ -> c.programas.remove(prog); Dados.atualizar(this, c) }
                    .setNegativeButton("Cancelar", null).show()
            }
        }.show()
    }
}
