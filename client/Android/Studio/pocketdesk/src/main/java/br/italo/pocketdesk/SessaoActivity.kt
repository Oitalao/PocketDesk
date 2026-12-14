package br.italo.pocketdesk

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import com.freerdp.freerdpcore.application.GlobalApp
import com.freerdp.freerdpcore.application.SessionState
import com.freerdp.freerdpcore.domain.BookmarkBase
import com.freerdp.freerdpcore.services.LibFreeRDP
import kotlin.math.roundToInt

/**
 * A sessão: o Windows inteiro, em pé e no tamanho do celular, desenhado pelo próprio
 * Windows (RDP). A tela do notebook não muda; quem estiver nele não é atrapalhado.
 */
class SessaoActivity : Activity(), LibFreeRDP.UIEventListener, GlobalApp.SessionEventListener {

    companion object {
        const val EXTRA_COMPUTADOR = "computador"
        const val EXTRA_PROGRAMA = "programa"

        const val TOQUE_DESCE = LibFreeRDP.TOUCH_DOWN
        const val TOQUE_SOBE = LibFreeRDP.TOUCH_UP
        const val TOQUE_MOVE = LibFreeRDP.TOUCH_MOTION
        const val TOQUE_CANCELA = LibFreeRDP.TOUCH_CANCEL

        // Códigos de tecla do Windows (VK_*)
        const val VK_BACK = 0x08
        const val VK_TAB = 0x09
        const val VK_RETURN = 0x0D
        const val VK_CONTROL = 0x11
        const val VK_MENU = 0x12 // Alt
        const val VK_ESCAPE = 0x1B
        const val VK_PRIOR = 0x21
        const val VK_NEXT = 0x22
        const val VK_END = 0x23
        const val VK_HOME = 0x24
        const val VK_LEFT = 0x25
        const val VK_UP = 0x26
        const val VK_RIGHT = 0x27
        const val VK_DOWN = 0x28
        const val VK_DELETE = 0x2E
        const val VK_A = 0x41
        const val VK_C = 0x43
        const val VK_L = 0x4C
        const val VK_R = 0x52
        const val VK_V = 0x56
        const val VK_LWIN = 0x5B
        const val VK_LSHIFT = 0xA0

        /** Sessões antigas ainda encerrando (Desconectar, "Tamanho das letras…", "Tentar de
         *  novo"): a conexão nova espera por elas, senão o fechamento da antiga derruba a nova. */
        private val encerrando = java.util.concurrent.atomic.AtomicInteger(0)

        /** Tela acesa só enquanto há uso: depois disso o celular apaga e bloqueia como sempre. */
        private const val TELA_ACESA_MS = 5 * 60_000L
    }

    private lateinit var comp: Computador
    private lateinit var tela: TelaView
    private lateinit var aviso: TextView
    /** Faixa "Reconectando…" no alto, durante a reconexão automática. */
    private lateinit var faixa: TextView
    /** O botão laranja do menu (mostra também o Ctrl/Shift segurados). */
    private var botao: TextView? = null
    /** O menu da sessão (painel dentro da janela). */
    private var painel: Painel? = null
    private val ui = Handler(Looper.getMainLooper())
    private var sessao: SessionState? = null
    private var inst = 0L
    @Volatile private var conectado = false
    private var saindo = false
    private var bloquearAoSair = false
    private var programaPendente: String? = null
    private var ultimaAreaTransferencia: String? = null
    private val areaTransferencia by lazy { getSystemService(ClipboardManager::class.java) }

    // ------------------------------------------------------------------ ciclo de vida

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        comp = Dados.achar(this, intent.getStringExtra(EXTRA_COMPUTADOR)) ?: return finish()
        programaPendente = intent.getStringExtra(EXTRA_PROGRAMA)

        atividade() // tela acesa enquanto houver uso (5 min sem toque/tecla: solta)
        window.setDecorFitsSystemWindows(false)

        tela = TelaView(this, this)
        aviso = Ui.texto(this, "Conectando ao ${comp.nome}…", 18f).apply { gravity = Gravity.CENTER }
        faixa = Ui.texto(this, "Reconectando…", 15f, negrito = true).apply {
            gravity = Gravity.CENTER
            val p = Ui.dp(this@SessaoActivity, 8)
            setPadding(p, p, p, p)
            setBackgroundColor(Ui.LARANJA)
            visibility = View.GONE
        }
        val raiz = FrameLayout(this).apply {
            addView(tela, FrameLayout.LayoutParams(-1, -1))
            addView(aviso, FrameLayout.LayoutParams(-1, -1))
            addView(faixa, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
            addView(botaoMenu())
        }
        // Com o teclado aberto, a imagem desliza para cima até o campo aparecer (o Windows não muda de tamanho).
        raiz.setOnApplyWindowInsetsListener { _, ins ->
            alturaTeclado = ins.getInsets(WindowInsets.Type.ime()).bottom
            deslizar()
            WindowInsets.CONSUMED
        }
        setContentView(raiz)
        painel = Painel(this, raiz)
        esconderBarras()

        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { mostrarMenu() }
        }
        areaTransferencia.addPrimaryClipChangedListener(ouvinteAreaTransferencia)
        tela.requestFocus()
        ouvirAvisos()
        // Área segura: a tela do computador não entra embaixo da câmera nem da barra de gestos.
        val m = windowManager.currentWindowMetrics
        val seg = m.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        (tela.layoutParams as FrameLayout.LayoutParams).apply {
            topMargin = seg.top; bottomMargin = seg.bottom; leftMargin = seg.left; rightMargin = seg.right
        }.also { tela.layoutParams = it }
        (faixa.layoutParams as FrameLayout.LayoutParams).topMargin = seg.top
        val largura = m.bounds.width() - seg.left - seg.right
        val altura = m.bounds.height() - seg.top - seg.bottom
        // Vindo da lista o dono já confirmou (digital/PIN). Tela recriada (letras, "Tentar de
        // novo") também. Só pede aqui se o Android tiver fechado o app e reaberto a sessão.
        if (Acesso.liberado(comp.id)) tela.post { conectar(largura, altura) }
        else tela.post {
            aviso.text = "Confirme que é você…"
            Acesso.pedir(this, comp.id, comp.nome, ok = {
                aviso.text = "Conectando ao ${comp.nome}…"
                conectar(largura, altura)
            }, desistiu = { finish() })
        }
    }

    @Deprecated("Android < 13")
    override fun onBackPressed() = mostrarMenu()

    override fun onResume() {
        super.onResume()
        if (inst != 0L && !conectado && !saindo && aviso.visibility == View.GONE && caiu) recreate()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) esconderBarras()
        else soltarTeclasFisicas() // menu, notificação, outro app: nada fica preso no Windows
    }

    override fun onPause() {
        soltarTeclasFisicas()
        soltarPresas()
        // Arrasto ou rolagem pela metade: solta no computador antes de sair da frente.
        if (ativa) gestos.cancelar() else gestos.parar()
        super.onPause()
    }

    override fun onDestroy() {
        areaTransferencia.removePrimaryClipChangedListener(ouvinteAreaTransferencia)
        ui.removeCallbacksAndMessages(null)
        soltarTeclasFisicas()
        soltarPresas()
        Mantem.desligar(this)
        try { servidorAvisos?.close() } catch (_: Exception) {}
        // Saiu de vez (Desconectar, Fechar, Voltar): a próxima abertura pela lista pede a digital de novo.
        if (isFinishing && ::comp.isInitialized) Acesso.revogar(comp.id)
        if (inst != 0L) {
            saindo = true
            // Antes de o teste do ajudante terminar, vale o que ele deu da última vez neste computador.
            val ehLinux = if (sondado) linux else (Dados.linux(this, comp.id) ?: false)
            val bloquear = bloquearAoSair && conectado && !reconectando && !ehLinux
            // Fora da thread principal (com a rede morta, esperar aqui travava o app). A memória da
            // sessão só é liberada depois que a thread do FreeRDP avisou que acabou
            // (OnDisconnected/OnConnectionFailure); "conectou" não basta: liberar com a thread
            // ainda encerrando derrubava o app. A sessão nova (tamanho das letras, "Tentar de
            // novo") espera esta acabar antes de conectar (encerrando).
            val i = inst
            val iniciada = threadIniciada
            inst = 0L
            encerrando.incrementAndGet()
            Thread {
                try {
                    if (bloquear) {
                        // Win+L: bloqueia a tela do Windows antes de sair (só no Desconectar).
                        LibFreeRDP.sendScancodeEvent(i, 0x15B, true)
                        LibFreeRDP.sendScancodeEvent(i, 0x26, true)
                        LibFreeRDP.sendScancodeEvent(i, 0x26, false)
                        LibFreeRDP.sendScancodeEvent(i, 0x15B, false)
                        Thread.sleep(300)
                    }
                    // cancelConnection: também interrompe uma conexão/reconexão ainda em andamento
                    // (o disconnect só age em sessão já conectada).
                    LibFreeRDP.cancelConnection(i)
                    var n = 0
                    while (iniciada && !threadAcabou && n++ < 250) Thread.sleep(100)
                    GlobalApp.unregisterSessionListener(i)
                    if (!iniciada || threadAcabou) GlobalApp.freeSession(i)
                    else android.util.Log.w("PocketDesk", "sessão $i não terminou em 25 s; memória não liberada")
                } catch (e: Exception) {
                    android.util.Log.w("PocketDesk", "fechar sessão: $e")
                } finally {
                    encerrando.decrementAndGet()
                }
            }.start()
        }
        filaTexto.shutdownNow()
        super.onDestroy()
    }

    private fun esconderBarras() {
        window.insetsController?.apply {
            hide(WindowInsets.Type.systemBars())
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    // ------------------------------------------------------------------ conexão

    /**
     * Prepara a ponte do token (libpocketdeskscard.so): o FreeRDP a abre pelo nome
     * (/winscard-module); carregar antes aqui garante que ela está no APK. Endereço = o mesmo
     * computador da conexão; a chave é a que o usuário digitou em Editar computador.
     */
    private fun ligarPonteToken(): Boolean {
        val guardada = try { Cofre.abrir(comp.tokenCifrado) } catch (e: Exception) { "" }
        val chave = guardada.ifEmpty { BuildConfig.TOKEN_SEGREDO }
        if (chave.length < 32) return false
        return try {
            System.loadLibrary("pocketdeskscard")
            val e = comp.endereco.trim()
            // "host:porta" (só IPv4/nome) -> host
            val host = if (e.count { it == ':' } == 1) e.substringBefore(':') else e.removePrefix("[").substringBefore(']')
            android.system.Os.setenv("POCKETDESK_SCARD_HOST", host, true)
            android.system.Os.setenv("POCKETDESK_SCARD_PORT", "43893", true)
            android.system.Os.setenv("POCKETDESK_SCARD_SEGREDO", chave, true)
            true
        } catch (t: Throwable) {
            false
        }
    }

    /** Espera a sessão anterior deste app terminar de fechar (até 25 s) e só então conecta. */
    private fun conectar(largura: Int, altura: Int) {
        if (encerrando.get() == 0) return conectarAgora(largura, altura)
        Thread {
            var n = 0
            while (encerrando.get() > 0 && n++ < 250) Thread.sleep(100)
            ui.post { if (!isFinishing && !isDestroyed) conectarAgora(largura, altura) }
        }.start()
    }

    private fun conectarAgora(largura: Int, altura: Int) {
        val senha = try {
            Cofre.abrir(comp.senhaCifrada)
        } catch (e: Exception) {
            return pedirSenha("Senha guardada ilegível", "Não deu para ler a senha guardada deste computador. Digite a senha de novo.")
        }
        val densidade = resources.displayMetrics.density
        val escala = if (comp.escala > 0) comp.escala
        // Automático: 80% da densidade do celular (no Edge, 200%). Com mais que isso, o Firefox
        // não cabe na largura (ele tem largura mínima) e a tela fica cortada à direita.
        else ((densidade * 80f / 25f).roundToInt() * 25).coerceIn(100, 500)
        val escalaDispositivo = when { escala >= 200 -> 180; escala >= 140 -> 140; else -> 100 }
        val usuario = if ('@' in comp.usuario && '\\' !in comp.usuario) "MicrosoftAccount\\${comp.usuario}" else comp.usuario

        val s = GlobalApp.createSession(null as BookmarkBase?, applicationContext)
        sessao = s
        inst = s.instance
        s.uiEventListener = this
        GlobalApp.registerSessionListener(inst, this)

        val args = mutableListOf(
            "pocketdesk",
            "/v:${comp.endereco}",
            "/u:$usuario",
            "/p:$senha",
            "/size:${largura and 1.inv()}x${altura and 1.inv()}",
            "/bpp:32",
            "/scale-desktop:$escala",
            "/scale-device:$escalaDispositivo",
            "/network:auto",
            if (LibFreeRDP.hasH264Support()) "/gfx:AVC444" else "/gfx",
            "/multitouch",
            // UM só /kbd: (com dois, o último vence). Layout ABNT2: a sessão nova abre nele, que
            // é o layout que Teclas.br supõe quando o ajudante não informar outro.
            "/kbd:layout:0x00010416,unicode:on",
            "/disp",
            "/clipboard",
            "/sound",
            "/smartcard",
            "/auto-reconnect",
            "/auto-reconnect-max-retries:30",
            "/client-hostname:pocketdesk",
        )
        // Token do computador: o Windows manda o cartão inteligente da sessão para o cliente; a
        // libpocketdeskscard.so devolve cada chamada, por TCP (porta 43893, dentro do Tailscale), ao
        // serviço PocketDeskToken do próprio computador, onde o token está plugado. Sem a lib ou sem
        // a chave do token, fica só o /smartcard (que no Android não acha leitor).
        if (ligarPonteToken()) args.add("/winscard-module:libpocketdeskscard.so")
        if (!LibFreeRDP.setArguments(inst, args.toTypedArray())) return erro("PocketDesk", "Configuração inválida.")
        threadIniciada = true
        Thread { LibFreeRDP.connect(inst) }.start()
    }

    /** A thread nativa da sessão foi criada (connect só a cria e volta na hora). */
    private var threadIniciada = false
    /** A thread nativa ACABOU (OnDisconnected/OnConnectionFailure): só então a memória pode ser
     *  liberada. "Conectou" não serve: a thread segue viva durante toda a sessão. */
    @Volatile private var threadAcabou = false
    /** Já conectou uma vez nesta tela (OnConnectionSuccess se repete a cada reconexão). */
    private var jaConectou = false
    /** Reconexão automática em andamento (faixa "Reconectando…" na tela). */
    private var reconectando = false
    /** O certificado mudou e o diálogo próprio já está na tela: a falha de conexão não abre outro. */
    @Volatile private var certRecusado = false

    /** Dá para mandar toque e tecla: conectado e fora de reconexão (senão chegariam atrasados). */
    private val ativa get() = conectado && !reconectando

    override fun onConnectionSuccess() {
        if (saindo || isDestroyed) return
        val primeira = !jaConectou
        jaConectou = true
        conectado = true
        reconectando = false
        faixa.visibility = View.GONE
        // Se a conexão caiu no meio de um toque com Shift, a sessão não fica com Shift preso.
        enviarTecla(VK_LSHIFT, false)
        enviarTecla(VK_CONTROL, false)
        soltarTeclasFisicas()
        aviso.visibility = View.GONE
        Mantem.ligar(this, comp.nome) // não faz nada se o serviço já está de pé
        if (primeira) {
            procurarAjudanteTexto()
            programaPendente?.let { p -> programaPendente = null; ui.postDelayed({ abrirPrograma(p) }, 2500) }
        }
        tamanhoMudou(tela.width, tela.height)
    }

    override fun onReconnecting(tentativa: Int) {
        if (saindo || isDestroyed) return
        reconectando = true
        soltarTeclasFisicas()
        // O Ctrl/Shift segurados são soltos na volta (onConnectionSuccess); aqui só o estado.
        presas.clear(); mostrarPresas(); gestos.parar()
        faixa.text = "Reconectando ao ${comp.nome}… (tentativa $tentativa)"
        faixa.visibility = View.VISIBLE
    }

    override fun onConnectionFailure() {
        threadAcabou = true
        if (saindo || isDestroyed) return
        val estava = conectado || reconectando
        conectado = false
        Mantem.desligar(this)
        if (certRecusado) return
        // O FreeRDP avisa "falha" (e não "desconectado") quando uma sessão ativa cai com erro.
        if (estava) return onDisconnected()
        falhou(ultimoErro())
    }

    private var caiu = false

    private fun ultimoErro(): Int = if (inst != 0L) LibFreeRDP.getLastError(inst) else 0

    override fun onDisconnected() {
        threadAcabou = true
        val reconectava = reconectando
        conectado = false
        reconectando = false
        if (isDestroyed) return
        faixa.visibility = View.GONE
        Mantem.desligar(this)
        if (saindo) return
        val codigo = ultimoErro()
        val causa = Erros.causa(codigo)
        android.util.Log.w("PocketDesk", "sessão terminou: 0x${Integer.toHexString(codigo)} $causa")
        // Senha mudou no meio (reconexão recusada): vai corrigir a senha, nunca repetir a velha.
        if (causa == CausaErro.SENHA || causa == CausaErro.CONTA_BLOQUEADA) return falhou(codigo)
        caiu = true
        val (titulo, texto) = when {
            causa == CausaErro.OUTRO_LUGAR || causa == CausaErro.ENCERRADA_NO_COMPUTADOR -> Erros.mensagem(causa, comp.nome)
            reconectava -> "Não deu para reconectar" to
                "A conexão com o ${comp.nome} caiu e não voltou depois de várias tentativas.\n\nConfira a internet do celular, se o Tailscale está ligado e se o computador está ligado. Depois toque em \"Tentar de novo\"."
            else -> "Conexão encerrada" to "A sessão com o ${comp.nome} caiu ou foi aberta em outro lugar."
        }
        Ui.dialogo(this).setTitle(titulo).setMessage(texto)
            .setPositiveButton("Tentar de novo") { _, _ -> recreate() }
            .setNegativeButton("Fechar") { _, _ -> finish() }
            .setCancelable(false).show()
    }

    /** Não conectou: explica a causa pelo último erro do FreeRDP. */
    private fun falhou(codigo: Int) {
        val causa = Erros.causa(codigo)
        android.util.Log.w("PocketDesk", "não conectou: 0x${Integer.toHexString(codigo)} $causa")
        if (causa == CausaErro.CANCELADA && saindo) return
        val (titulo, texto) = Erros.mensagem(causa, comp.nome)
        // Senha recusada ou conta bloqueada: "Tentar de novo" repetiria a mesma senha e ajudaria a
        // bloquear a conta (o Windows bloqueia depois de 10 erros). Leva a corrigir a senha.
        if (causa == CausaErro.SENHA || causa == CausaErro.CONTA_BLOQUEADA) return pedirSenha(titulo, texto)
        erro(titulo, texto)
    }

    private fun erro(titulo: String, msg: String) {
        if (isFinishing) return
        aviso.visibility = View.GONE
        Ui.dialogo(this).setTitle(titulo).setMessage(msg)
            .setPositiveButton("Tentar de novo") { _, _ -> recreate() }
            .setNegativeButton("Voltar") { _, _ -> finish() }
            .setCancelable(false).show()
    }

    /** Explica e oferece corrigir a senha guardada (e só então conectar de novo). */
    private fun pedirSenha(titulo: String, msg: String) {
        if (isFinishing) return
        aviso.visibility = View.GONE
        Ui.dialogo(this).setTitle(titulo).setMessage(msg)
            .setPositiveButton("Corrigir a senha") { _, _ -> digitarSenhaNova() }
            .setNegativeButton("Voltar") { _, _ -> finish() }
            .setCancelable(false).show()
    }

    private fun digitarSenhaNova() {
        val campo = Ui.campo(this, "Senha do ${comp.nome}", "", senha = true)
        Ui.dialogo(this).setTitle("Senha do ${comp.nome}")
            .setMessage("Usuário: ${comp.usuario}")
            .setView(Ui.coluna(this, campo))
            .setPositiveButton("Salvar e conectar") { _, _ ->
                val s = campo.text.toString()
                if (s.isEmpty()) return@setPositiveButton pedirSenha("Senha vazia", "Digite a senha do computador.")
                try {
                    comp.senhaCifrada = Cofre.fechar(s)
                    Dados.atualizar(this, comp)
                } catch (e: Exception) {
                    return@setPositiveButton pedirSenha("Não deu para guardar", "O celular não conseguiu guardar a senha. Tente de novo.")
                }
                recreate()
            }
            .setNegativeButton("Voltar") { _, _ -> finish() }
            .setCancelable(false).show()
    }

    // ------------------------------------------------------------------ tamanho

    private var tentativasTamanho = 0

    /** Pede ao Windows para mudar a resolução para o tamanho atual da tela; tenta de novo se o canal ainda não abriu. */
    private val enviarTamanho: Runnable = object : Runnable {
        override fun run() {
            val w = tela.width and 1.inv()
            val h = tela.height and 1.inv()
            val img = tela.imagem
            if (w < 200 || h < 200 || (img != null && img.width == w && img.height == h)) return
            if (ativa && LibFreeRDP.sendMonitorLayout(inst, w, h)) return
            if (++tentativasTamanho <= 20) ui.postDelayed(this, 1000)
        }
    }

    fun tamanhoMudou(w: Int, h: Int) {
        tentativasTamanho = 0
        ui.removeCallbacks(enviarTamanho)
        ui.postDelayed(enviarTamanho, 300)
    }

    // ------------------------------------------------------------------ teclado e deslize

    private var alturaTeclado = 0
    /** Parte de baixo do campo que precisa ficar visível (em pixels da tela). */
    @Volatile var alvoY = 0

    private fun deslizar() {
        if (alturaTeclado <= 0) { tela.animate().translationY(0f).setDuration(120).start(); return }
        val lp = tela.layoutParams as FrameLayout.LayoutParams
        val visivel = tela.height - (alturaTeclado - lp.bottomMargin).coerceAtLeast(0)
        val margem = Ui.dp(this, 16)
        val desloca = (tela.paraTelaY(alvoY).toInt() + margem - visivel).coerceIn(0, alturaTeclado)
        tela.animate().translationY(-desloca.toFloat()).setDuration(120).start()
    }

    private fun abrirTeclado() {
        val imm = getSystemService(InputMethodManager::class.java)
        tela.requestFocus()
        imm.restartInput(tela)
        if (!imm.showSoftInput(tela, InputMethodManager.SHOW_IMPLICIT)) window.insetsController?.show(WindowInsets.Type.ime())
    }

    private fun fecharTeclado() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(tela.windowToken, 0)
    }

    /** Recebe do ajudante do PocketDesk (no computador) o aviso de que um campo de texto ganhou o foco. */
    @Volatile private var servidorAvisos: java.net.ServerSocket? = null

    private fun ouvirAvisos() {
        Thread {
            // Todos os endereços do computador (um nome pode ter mais de um, ex.: IPv4 e IPv6 do Tailscale).
            val permitidos = try {
                java.net.InetAddress.getAllByName(comp.endereco).map { it.hostAddress }.toSet()
            } catch (e: Exception) { android.util.Log.w("PocketDesk", "não resolveu ${comp.endereco}: $e"); emptySet() }
            try {
                val srv = java.net.ServerSocket().apply { reuseAddress = true; bind(java.net.InetSocketAddress(43890)) }
                servidorAvisos = srv
                // A tela fechou antes do bind: o onDestroy não viu o socket; fecha aqui, senão a
                // porta fica presa e o teclado automático das próximas sessões para de funcionar.
                if (isFinishing || isDestroyed) { srv.close(); return@Thread }
                while (!srv.isClosed) {
                    val c = srv.accept()
                    try {
                        c.soTimeout = 3000
                        if (c.inetAddress.hostAddress !in permitidos) {
                            android.util.Log.w("PocketDesk", "aviso de teclado recusado de ${c.inetAddress.hostAddress}")
                            continue
                        }
                        val linha = c.getInputStream().bufferedReader().readLine() ?: continue
                        val p = linha.trim().split(' ')
                        ui.post {
                            if (!conectado) return@post
                            // "abrir x y w h [layout]" / "fechar [layout]": o layout (KLID) da
                            // janela em foco escolhe a tabela de teclas (ajudante antigo não manda).
                            val klid = p.getOrNull(if (p[0] == "fechar") 1 else 5)
                            if (klid != null && klid.length == 8) layoutWindows = klid
                            if (p[0] == "abrir" && p.size >= 5) {
                                val cy = p[2].toIntOrNull() ?: 0
                                // Sem posição (alguns programas no Linux): fica a do último toque.
                                if (cy > 0) alvoY = cy + (p[4].toIntOrNull() ?: 0)
                                val aberto = window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
                                if (aberto) deslizar() else abrirTeclado()
                            } else if (p[0] == "fechar") {
                                fecharTeclado()
                            }
                        }
                    } catch (e: Exception) {
                        android.util.Log.w("PocketDesk", "aviso de teclado falhou: $e")
                    } finally { try { c.close() } catch (_: Exception) {} }
                }
            } catch (e: Exception) {
                if (!isDestroyed) android.util.Log.w("PocketDesk", "porta 43890 parou: $e")
            }
        }.apply { isDaemon = true }.start()
    }

    // ------------------------------------------------------------------ entrada

    // O dedo faz o que o mouse do PC faz (regras e testes em Gestos.kt): toque = clique;
    // dois toques = clique duplo; segurar e soltar = botão direito; segurar e arrastar =
    // arrastar com o botão esquerdo (mover janela, escolher vários arquivos, levar de uma
    // pasta a outra); arrastar direto = rolar. Até a 1.3 tudo ia como toque de verdade
    // (RDPEI), e o Windows trata toque diferente de mouse: arrastar rolava em vez de
    // selecionar, e o menu da mensagem do WhatsApp Web não abria. O clique como mouse também
    // é o que a tela segura do UAC e o console aceitam (era o papel do antigo "eco de mouse").
    private val gestos: Gestos by lazy {
        Gestos(Ui.dp(this, 10), Ui.dp(this, 28), Ui.dp(this, 24), object : SaidaGestos {
            override fun mouse(x: Int, y: Int, flags: Int) {
                LibFreeRDP.sendCursorEvent(inst, x, y, flags)
                tela.moverCursor(x, y)
            }

            override fun toque(tipo: Int, dedo: Int, x: Int, y: Int) {
                tela.esconderCursor()
                LibFreeRDP.sendTouchEvent(inst, tipo, dedo, x, y)
            }

            override fun roda(x: Int, y: Int, horizontal: Boolean, positivo: Boolean) {
                val base = if (horizontal) 0x0400 else 0x0200 // PTR_HWHEEL / PTR_WHEEL
                val f = if (positivo) base or 0x78 else base or 0x0100 or (0x200 - 0x78)
                LibFreeRDP.sendCursorEvent(inst, x, y, f)
            }

            override fun agendarSegurar(ligar: Boolean) {
                ui.removeCallbacks(segurou)
                if (ligar) ui.postDelayed(segurou, Gestos.SEGURAR_MS)
            }

            override fun vibrar() {
                // Vibração própria (curta): o aviso de "segurou" não pode depender de a vibração
                // de toque do Android estar ligada, senão não dá para saber quando soltar.
                try {
                    getSystemService(android.os.Vibrator::class.java)
                        .vibrate(android.os.VibrationEffect.createOneShot(25, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
                } catch (e: Exception) {
                    tela.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                }
            }
        })
    }
    private val segurou: Runnable = Runnable { if (ativa) gestos.segurou() }

    fun toque(tipo: Int, dedo: Int, x: Int, y: Int) {
        if (tipo == TOQUE_DESCE) { alvoY = y; atividade() }
        if (!ativa) { gestos.parar(); return }
        gestos.temToque = LibFreeRDP.hasTouch(inst)
        gestos.evento(tipo, dedo, x, y, SystemClock.uptimeMillis())
    }

    /** Toque rápido com dois dedos: botão direito no ponto do primeiro dedo. */
    fun botaoDireito(x: Int, y: Int) {
        atividade()
        if (ativa) gestos.botaoDireito(x, y)
    }

    // ---- Ctrl e Shift "segurados" pelo menu: escolher vários itens tocando, como no PC ----
    private val presas = linkedSetOf<Int>()

    private fun alternarPresa(vk: Int) {
        atividade()
        if (!ativa) return
        if (presas.remove(vk)) enviarTecla(vk, false)
        else { presas.add(vk); enviarTecla(vk, true) }
        mostrarPresas()
    }

    /** Solta no computador o Ctrl/Shift segurados (sair, segundo plano, reconexão). */
    private fun soltarPresas() {
        if (presas.isEmpty()) return
        if (inst != 0L) presas.forEach { enviarTecla(it, false) }
        presas.clear()
        mostrarPresas()
    }

    /** O botão laranja mostra o que está segurado, para ninguém esquecer o Ctrl apertado. */
    private fun mostrarPresas() {
        val b = botao ?: return
        val nomes = presas.map { if (it == VK_CONTROL) "Ctrl" else "Shift" }
        b.text = if (nomes.isEmpty()) "☰" else nomes.joinToString("\n")
        b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (nomes.isEmpty()) 20f else 11f)
        b.alpha = if (nomes.isEmpty()) 0.55f else 0.95f
    }

    // ---- Texto pelo ajudante do Linux (digita qualquer caractere); sem ele, vai pelo RDP ----
    @Volatile private var ajudanteTexto = false
    /** O teste do ajudante (Linux ou Windows) já terminou nesta sessão. */
    @Volatile private var sondado = false
    private val filaTexto = java.util.concurrent.Executors.newSingleThreadExecutor()

    // ---- Windows: texto como teclas de verdade (Teclas.kt), no layout da janela em foco ----
    /** KLID do layout ativo, informado pelo ajudante; null = ainda não informou (vale ABNT2). */
    @Volatile private var layoutWindows: String? = null

    private fun procurarAjudanteTexto() {
        filaTexto.execute {
            // Três tentativas: logo após conectar, o caminho do Tailscale ainda pode estar abrindo.
            for (tentativa in 1..3) {
                ajudanteTexto = try {
                    java.net.Socket().use { it.connect(java.net.InetSocketAddress(comp.endereco, 43891), 1500) }
                    true
                } catch (_: Exception) { false }
                if (ajudanteTexto) break
                Thread.sleep(500)
            }
            sondado = true
            Dados.guardarLinux(this, comp.id, ajudanteTexto)
            android.util.Log.d("PocketDesk", "ajudante de texto: $ajudanteTexto")
            if (ajudanteTexto) comandoLinux("letras " + letrasLinux())
        }
    }

    /** Computador Linux = tem o ajudante do PocketDesk (o Windows não tem a porta 43891). */
    private val linux get() = ajudanteTexto

    /** Tamanho das letras no Linux (o Cinnamon só tem escala inteira; as letras são fracionárias). */
    private fun letrasLinux(): String = String.format(java.util.Locale.US, "%.2f",
        if (comp.escala > 0) comp.escala / 133.33 else 1.5)

    private fun comandoLinux(c: String) = digitarPeloAjudante("\u0001" + c)

    private fun digitarPeloAjudante(t: String) {
        if (filaTexto.isShutdown) return
        filaTexto.execute {
            // Uma segunda tentativa: um BackSpace perdido no meio corromperia o texto seguinte.
            for (tentativa in 1..2) {
                try {
                    java.net.Socket().use { s ->
                        s.connect(java.net.InetSocketAddress(comp.endereco, 43891), 1500)
                        s.getOutputStream().write(t.toByteArray(Charsets.UTF_8))
                    }
                    break
                } catch (e: Exception) {
                    if (tentativa == 2) android.util.Log.w("PocketDesk", "texto não chegou ao ajudante: $e")
                }
            }
        }
    }

    /** Nome da tecla para o xdotool (Linux: as teclas vão pelo ajudante, na mesma fila do texto). */
    private fun nomeLinux(vk: Int): String? = when (vk) {
        VK_BACK -> "BackSpace"; VK_TAB -> "Tab"; VK_RETURN -> "Return"; VK_ESCAPE -> "Escape"
        VK_DELETE -> "Delete"; VK_LEFT -> "Left"; VK_RIGHT -> "Right"; VK_UP -> "Up"; VK_DOWN -> "Down"
        VK_HOME -> "Home"; VK_END -> "End"; VK_PRIOR -> "Prior"; VK_NEXT -> "Next"
        VK_LWIN -> "super"; VK_CONTROL -> "ctrl"; VK_MENU -> "alt"; 0xA0, 0x10 -> "shift"
        in 0x41..0x5A -> vk.toChar().lowercaseChar().toString()
        in 0x30..0x39 -> vk.toChar().toString()
        0x20 -> "space"
        else -> null
    }

    /**
     * Manda a tecla ao computador pela POSIÇÃO (scancode, conjunto 1 do PC; 0x100 = estendida),
     * e não pelo código virtual. O motor converte código virtual por uma tabela em que o Ctrl e o
     * Alt genéricos (VK_CONTROL, VK_MENU) não existem — saíam como nada, e Ctrl+C, Ctrl+V, Alt+←
     * e o "Segurar Ctrl" não chegavam — e as teclas estendidas (setas, tecla Windows, Home, End)
     * só são achadas com o bit KBDEXT no código, que o app não manda: também saíam como nada.
     * O teclado físico já usa este caminho e funciona.
     */
    private fun enviarTecla(vk: Int, desce: Boolean) {
        if (inst == 0L) return
        val sc = scancodeDe(vk)
        if (sc != 0) LibFreeRDP.sendScancodeEvent(inst, sc, desce)
        else LibFreeRDP.sendKeyEvent(inst, vk, desce)
    }

    private fun scancodeDe(vk: Int): Int = when (vk) {
        VK_ESCAPE -> 0x01; VK_TAB -> 0x0F; VK_RETURN -> 0x1C; VK_BACK -> 0x0E; 0x20 -> 0x39
        VK_CONTROL, 0xA2 -> 0x1D; 0x10, VK_LSHIFT -> 0x2A; VK_MENU, 0xA4 -> 0x38
        VK_LWIN -> 0x15B
        VK_UP -> 0x148; VK_DOWN -> 0x150; VK_LEFT -> 0x14B; VK_RIGHT -> 0x14D
        VK_HOME -> 0x147; VK_END -> 0x14F; VK_PRIOR -> 0x149; VK_NEXT -> 0x151
        VK_DELETE -> 0x153; 0x2D -> 0x152
        in 0x41..0x5A -> intArrayOf(0x1E, 0x30, 0x2E, 0x20, 0x12, 0x21, 0x22, 0x23, 0x17, 0x24, 0x25, 0x26, 0x32,
            0x31, 0x18, 0x19, 0x10, 0x13, 0x1F, 0x14, 0x16, 0x2F, 0x11, 0x2D, 0x15, 0x2C)[vk - 0x41]
        0x30 -> 0x0B
        in 0x31..0x39 -> 0x02 + (vk - 0x31)
        in 0x70..0x79 -> 0x3B + (vk - 0x70) // F1..F10
        0x7A -> 0x57; 0x7B -> 0x58          // F11, F12
        else -> 0
    }

    fun tecla(vk: Int) {
        atividade()
        if (!ativa) return
        if (linux) { nomeLinux(vk)?.let { comandoLinux("tecla $it"); return } }
        enviarTecla(vk, true)
        enviarTecla(vk, false)
    }

    private fun combinacao(vararg vks: Int) {
        atividade()
        if (!ativa) return
        if (linux) {
            val nomes = vks.map { nomeLinux(it) }
            if (nomes.all { it != null }) { comandoLinux("tecla " + nomes.joinToString("+")); return }
        }
        vks.forEach { enviarTecla(it, true) }
        vks.reversed().forEach { enviarTecla(it, false) }
        // O atalho soltou um Ctrl/Shift que estava segurado pelo menu: aperta de novo.
        presas.forEach { if (it in vks) enviarTecla(it, true) }
    }

    fun digitar(t: String) {
        atividade()
        if (!ativa) return
        // Shift segurado pelo menu é para escolher itens; ao digitar ele é solto (o Ctrl fica: Ctrl + letra é atalho).
        if (presas.remove(VK_LSHIFT)) { enviarTecla(VK_LSHIFT, false); mostrarPresas() }
        if (ajudanteTexto) {
            // Tudo pela mesma fila do ajudante (Enter e Tab como teclas), para não sair fora de ordem.
            val pedaco = StringBuilder()
            for (c in t) {
                if (c == '\n' || c == '\t') {
                    if (pedaco.isNotEmpty()) { digitarPeloAjudante(pedaco.toString()); pedaco.clear() }
                    comandoLinux(if (c == '\n') "tecla Return" else "tecla Tab")
                } else if (c != '\r') pedaco.append(c)
            }
            if (pedaco.isNotEmpty()) digitarPeloAjudante(pedaco.toString())
            return
        }
        // Windows: teclas de verdade (scancode + Shift + tecla morta), que todo programa aceita,
        // inclusive o PowerShell, console elevado e a tela do UAC. Unicode só para o que o
        // layout não tem (emoji, ª, §...). Tudo vai na mesma fila de eventos do FreeRDP, na
        // ordem; cada toque solta o Shift logo depois, e no fim o Shift é solto de novo por
        // garantia (Shift preso seria desastre).
        val tabela = Teclas.tabela(layoutWindows)
        val unicode = LibFreeRDP.isUnicodeInputSupported(inst)
        try {
            for (c in t) {
                when (c) {
                    '\n' -> tecla(VK_RETURN)
                    '\t' -> tecla(VK_TAB)
                    '\r' -> {}
                    else -> {
                        val seq = tabela?.get(c)
                        if (seq != null) seq.forEach { toqueTecla(it) }
                        else if (unicode) {
                            LibFreeRDP.sendUnicodeKeyEvent(inst, c.code, true)
                            LibFreeRDP.sendUnicodeKeyEvent(inst, c.code, false)
                        }
                    }
                }
            }
        } finally {
            LibFreeRDP.sendKeyEvent(inst, VK_LSHIFT, false)
        }
    }

    /** Um toque da tabela de Teclas.kt: scancode (como o VK que o JNI converte nele) e Shift. */
    private fun toqueTecla(k: Int) {
        val vk = Teclas.vkDoScancode[k and 0xFF] ?: return
        val shift = (k and Teclas.SHIFT) != 0
        if (shift) LibFreeRDP.sendKeyEvent(inst, VK_LSHIFT, true)
        try {
            LibFreeRDP.sendKeyEvent(inst, vk, true)
            LibFreeRDP.sendKeyEvent(inst, vk, false)
        } finally {
            if (shift) LibFreeRDP.sendKeyEvent(inst, VK_LSHIFT, false)
        }
    }

    fun teclaAndroid(e: KeyEvent): Boolean {
        val vk = when (e.keyCode) {
            KeyEvent.KEYCODE_DEL -> VK_BACK
            KeyEvent.KEYCODE_FORWARD_DEL -> VK_DELETE
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> VK_RETURN
            KeyEvent.KEYCODE_TAB -> VK_TAB
            KeyEvent.KEYCODE_ESCAPE -> VK_ESCAPE
            KeyEvent.KEYCODE_DPAD_LEFT -> VK_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> VK_RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> VK_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> VK_DOWN
            KeyEvent.KEYCODE_MOVE_HOME -> VK_HOME
            KeyEvent.KEYCODE_MOVE_END -> VK_END
            KeyEvent.KEYCODE_PAGE_UP -> VK_PRIOR
            KeyEvent.KEYCODE_PAGE_DOWN -> VK_NEXT
            else -> 0
        }
        if (vk != 0) { tecla(vk); return true }
        val u = e.unicodeChar
        if (u > 0) { digitar(String(Character.toChars(u))); return true }
        return false
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) return super.onKeyDown(keyCode, event)
        return teclaAndroid(event) || super.onKeyDown(keyCode, event)
    }

    // ---- Teclado físico (USB/Bluetooth): tecla real, com descer e subir ----
    // O teclado na tela (IME) não passa aqui: ele fala pela InputConnection da TelaView
    // (commitText/sendKeyEvent, aparelho virtual) e segue o caminho do digitar()/Teclas.kt.

    /** Scancodes que o Windows acha que estão apertados agora (por este teclado físico). */
    private val teclasPresas = mutableSetOf<Int>()

    private fun ehTecladoFisico(e: KeyEvent): Boolean {
        if (e.deviceId == KeyCharacterMap.VIRTUAL_KEYBOARD) return false
        when (e.keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_HOME -> return false
        }
        val d = e.device ?: return false
        return !d.isVirtual && (e.source and InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD &&
            d.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (ehTecladoFisico(e)) {
            val sc = TecladoFisico.scancode(e.scanCode, e.keyCode)
            if (sc != null) {
                atividade()
                // Fora de sessão (conectando, reconectando) a tecla é engolida: não vira texto aqui.
                if (!ativa) return true
                when (e.action) {
                    KeyEvent.ACTION_DOWN -> { LibFreeRDP.sendScancodeEvent(inst, sc, true); teclasPresas.add(sc) }
                    KeyEvent.ACTION_UP -> { LibFreeRDP.sendScancodeEvent(inst, sc, false); teclasPresas.remove(sc) }
                }
                return true
            }
        }
        return super.dispatchKeyEvent(e)
    }

    /** Solta no Windows tudo o que o teclado físico deixou apertado (Ctrl, Alt, Shift, Win...):
     *  ao perder o foco, ir para segundo plano, reconectar ou sair. */
    private fun soltarTeclasFisicas() {
        if (teclasPresas.isEmpty()) return
        if (inst != 0L) teclasPresas.forEach { LibFreeRDP.sendScancodeEvent(inst, it, false) }
        teclasPresas.clear()
    }

    // ---- Tela acesa só com uso: 5 min sem toque/tecla, solta a trava e o celular apaga sozinho ----
    private var telaAcesa = false
    private var ultimaAtividade = 0L
    private val apagarTela = object : Runnable {
        override fun run() {
            val resto = TELA_ACESA_MS - (SystemClock.uptimeMillis() - ultimaAtividade)
            if (resto > 0) { ui.postDelayed(this, resto); return }
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            telaAcesa = false
        }
    }

    /** Houve toque ou tecla: mantém a tela acesa por mais 5 minutos. */
    fun atividade() {
        ultimaAtividade = SystemClock.uptimeMillis()
        if (telaAcesa) return
        telaAcesa = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ui.postDelayed(apagarTela, TELA_ACESA_MS)
    }

    private fun alternarTeclado() {
        val aberto = window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
        // Espera o painel do menu sumir (animação curta) antes de abrir ou fechar o teclado.
        ui.postDelayed({ if (aberto) fecharTeclado() else abrirTeclado() }, 150)
    }

    /** Abre um programa: no Linux pelo ajudante; no Windows pela janela Executar (Win+R). */
    private fun abrirPrograma(comando: String) {
        if (linux) {
            val c = when (comando.lowercase()) { "explorer", "explorer.exe" -> "nemo"; else -> comando }
            comandoLinux("executar $c"); return
        }
        combinacao(VK_LWIN, VK_R)
        ui.postDelayed({ digitar(comando); tecla(VK_RETURN) }, 900)
    }

    // ------------------------------------------------------------------ menu

    @SuppressLint("ClickableViewAccessibility")
    private fun botaoMenu(): View {
        val tam = Ui.dp(this, 46)
        val b = Ui.texto(this, "☰", 20f, negrito = true).apply {
            gravity = Gravity.CENTER
            background = Ui.fundoArredondado(Ui.LARANJA, tam / 2f)
            alpha = 0.55f
            layoutParams = FrameLayout.LayoutParams(tam, tam, Gravity.END or Gravity.CENTER_VERTICAL).apply {
                rightMargin = Ui.dp(this@SessaoActivity, 4)
            }
        }
        // Arrasta para cima e para baixo; toque abre o menu.
        var inicioY = 0f; var inicioTrans = 0f; var arrastou = false
        b.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { inicioY = e.rawY; inicioTrans = v.translationY; arrastou = false }
                MotionEvent.ACTION_MOVE -> {
                    val d = e.rawY - inicioY
                    if (kotlin.math.abs(d) > Ui.dp(this, 8)) arrastou = true
                    if (arrastou) {
                        val limite = (tela.height - tam) / 2f
                        v.translationY = (inicioTrans + d).coerceIn(-limite, limite)
                    }
                }
                MotionEvent.ACTION_UP -> if (!arrastou) mostrarMenu()
            }
            true
        }
        botao = b
        return b
    }

    private fun mostrarMenu() {
        val p = painel ?: return
        if (p.aberto) { p.fechar(); return }
        atividade()
        val programas = comp.programas.filterNot { it.areaDeTrabalho }
        val tecladoAberto = window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
        val ctrl = VK_CONTROL in presas
        val shift = VK_LSHIFT in presas
        p.abrir(comp.nome, if (conectado) "Conectado" else "Sem conexão", if (tecladoAberto) alturaTeclado else 0,
            desconectar = { bloquearAoSair = true; saindo = true; finish() }) {
            grade(2, listOf(
                Painel.Item(if (tecladoAberto) "Fechar teclado" else "Teclado", "Digitar no computador") { alternarTeclado() },
                if (linux) Painel.Item("Aplicativos", "Menu de aplicativos") { tecla(VK_LWIN) }
                else Painel.Item("Iniciar", "Tecla Windows") { tecla(VK_LWIN) },
            ))
            secao("Atalhos")
            grade(2, listOf(
                Painel.Item("Copiar", "Ctrl + C") { combinacao(VK_CONTROL, VK_C) },
                Painel.Item("Colar", "Ctrl + V") { combinacao(VK_CONTROL, VK_V) },
                Painel.Item("Selecionar tudo", "Ctrl + A") { combinacao(VK_CONTROL, VK_A) },
                Painel.Item("Voltar página", "Alt + ←") { combinacao(VK_MENU, VK_LEFT) },
            ))
            secao("Teclas")
            grade(3, listOf(
                Painel.Item("Esc", fica = true) { tecla(VK_ESCAPE) },
                Painel.Item("Tab", fica = true) { tecla(VK_TAB) },
                Painel.Item("Enter", fica = true) { tecla(VK_RETURN) },
                null,
                Painel.Item("↑", fica = true) { tecla(VK_UP) },
                null,
                Painel.Item("←", fica = true) { tecla(VK_LEFT) },
                Painel.Item("↓", fica = true) { tecla(VK_DOWN) },
                Painel.Item("→", fica = true) { tecla(VK_RIGHT) },
            ), compacto = true)
            secao("Escolher vários itens")
            grade(2, listOf(
                Painel.Item(if (ctrl) "Ctrl segurado" else "Segurar Ctrl",
                    if (ctrl) "Toque para soltar" else "Escolher um a um", ligado = ctrl) { alternarPresa(VK_CONTROL) },
                Painel.Item(if (shift) "Shift segurado" else "Segurar Shift",
                    if (shift) "Toque para soltar" else "Do primeiro ao último", ligado = shift) { alternarPresa(VK_LSHIFT) },
            ))
            if (programas.isNotEmpty()) {
                secao("Abrir programa")
                grade(2, programas.map { pr -> Painel.Item(pr.nome) { abrirPrograma(pr.caminho) } })
            }
            secao("Ajustes")
            grade(2, listOf(
                Painel.Item("Tamanho das letras") { escolherTamanho() },
                Painel.Item("Como usar o toque") { ajudaDoToque() },
            ))
        }
    }

    private fun ajudaDoToque() {
        Ui.dialogo(this).setTitle("Como usar o toque")
            .setMessage(
                "Tocar: clique.\n" +
                "Tocar duas vezes: clique duplo (abrir).\n" +
                "Segurar até vibrar e soltar: botão direito (menu).\n" +
                "Segurar até vibrar e arrastar: arrastar como no mouse. Serve para mover a janela pela barra de título, levar arquivos de uma pasta a outra e, começando num espaço vazio, escolher vários com o retângulo.\n" +
                "Arrastar sem segurar: rolar a página.\n" +
                "Tocar com dois dedos: botão direito.\n" +
                "Abrir e fechar dois dedos: ampliar a imagem.\n\n" +
                "Para escolher vários arquivos tocando em cada um, use \"Segurar o Ctrl\" neste menu e solte depois."
            )
            .setPositiveButton("Entendi", null).show()
    }

    private fun escolherTamanho() {
        // As mesmas opções do cadastro (até 350%), com a gravada marcada.
        val valores = Escalas.opcoes(comp.escala)
        val nomes = valores.map { Escalas.nome(it) }.toTypedArray()
        Ui.dialogo(this).setTitle("Tamanho das letras")
            .setSingleChoiceItems(nomes, Escalas.indice(comp.escala).coerceAtLeast(0)) { d, i ->
                d.dismiss()
                comp.escala = valores[i]
                Dados.atualizar(this, comp)
                if (linux) { comandoLinux("letras " + letrasLinux()); return@setSingleChoiceItems }
                // Reconecta na mesma sessão do Windows com o novo tamanho (os programas continuam abertos).
                saindo = true
                recreate()
            }.show()
    }

    // ------------------------------------------------------------------ área de transferência

    private val ouvinteAreaTransferencia = ClipboardManager.OnPrimaryClipChangedListener {
        val t = areaTransferencia.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        if (t != null && t != ultimaAreaTransferencia && ativa) {
            ultimaAreaTransferencia = t
            LibFreeRDP.sendClipboardData(inst, t)
        }
    }

    override fun OnRemoteClipboardChanged(data: String?) {
        if (data == null) return
        ui.post {
            ultimaAreaTransferencia = data
            // Texto enorme (ex.: Ctrl+C num arquivo inteiro) derrubava o app no setPrimaryClip.
            if (!AreaTransferencia.cabe(data)) {
                Toast.makeText(this, "O texto copiado no ${comp.nome} é grande demais (${data.length / 1000} mil caracteres) e não foi copiado no celular.", Toast.LENGTH_LONG).show()
                return@post
            }
            try {
                val clip = ClipData.newPlainText("PocketDesk", data)
                // Conteúdo sensível (pode ser senha ou dado de cliente): o Android 13+ não mostra a
                // prévia do texto a cada Ctrl+C. (= ClipDescription.EXTRA_IS_SENSITIVE)
                clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                areaTransferencia.setPrimaryClip(clip)
            } catch (e: Exception) {
                android.util.Log.w("PocketDesk", "área de transferência: $e")
                Toast.makeText(this, "Não deu para copiar no celular o texto do ${comp.nome}.", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun OnRemoteClipboardImageChanged(data: ByteArray?) {}

    // ------------------------------------------------------------------ imagem

    private fun novaImagem(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        tela.imagem = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        tela.postInvalidate()
    }

    override fun OnSettingsChanged(width: Int, height: Int, bpp: Int) = novaImagem(width, height)
    override fun OnGraphicsResize(width: Int, height: Int, bpp: Int) = novaImagem(width, height)

    override fun OnGraphicsUpdate(x: Int, y: Int, width: Int, height: Int) {
        val b = tela.imagem ?: return
        LibFreeRDP.updateGraphics(inst, b, x, y, width, height)
        tela.postInvalidate()
    }

    // ------------------------------------------------------------------ segurança

    override fun OnAuthenticate(u: StringBuilder?, d: StringBuilder?, p: StringBuilder?) = false
    override fun OnGatewayAuthenticate(u: StringBuilder?, d: StringBuilder?, p: StringBuilder?) = false

    /** Confia no certificado da primeira conexão; se ele mudar depois, recusa. */
    private fun conferirCertificado(host: String, porta: Long, digital: String): Int {
        val chave = "$host:$porta"
        val guardada = Dados.certificado(this, chave)
        if (guardada == null) { Dados.guardarCertificado(this, chave, digital); return 2 }
        if (guardada == digital) return 2
        certRecusado = true
        ui.post {
            Ui.dialogo(this).setTitle("Certificado diferente")
                .setMessage("O ${comp.nome} apresentou uma identidade diferente da primeira vez. Se você reinstalou o sistema ou trocou o certificado, toque em \"Confiar no novo\". Se não, pode ser outra máquina se passando por ele.")
                .setPositiveButton("Confiar no novo") { _, _ -> Dados.esquecerCertificado(this, chave); recreate() }
                .setNegativeButton("Voltar") { _, _ -> finish() }
                .setCancelable(false).show()
        }
        return 0
    }

    override fun OnVerifiyCertificateEx(
        host: String, port: Long, commonName: String?, subject: String?, issuer: String?,
        fingerprint: String, flags: Long,
    ) = conferirCertificado(host, port, fingerprint)

    override fun OnVerifyChangedCertificateEx(
        host: String, port: Long, commonName: String?, subject: String?, issuer: String?,
        fingerprint: String, oldSubject: String?, oldIssuer: String?, oldFingerprint: String?, flags: Long,
    ) = conferirCertificado(host, port, fingerprint)

    override fun OnExperimentalFeature(feature: Int) = true

    // ------------------------------------------------------------------ não usados (modo área de trabalho)

    // O desenho do ponteiro do computador (seta, mão, redimensionar, "não pode soltar aqui").
    override fun OnPointerSet(pixels: IntArray?, width: Int, height: Int, hotX: Int, hotY: Int) = tela.cursorNovo(pixels, width, height, hotX, hotY)
    override fun OnPointerSetNull() = tela.cursorNovo(null, 0, 0, 0, 0)
    override fun OnPointerSetDefault() = tela.cursorNovo(null, 0, 0, 0, 0)
    override fun OnRailWindowUpdate(windowId: Long, width: Int, height: Int, pixels: IntArray?) {}
    override fun OnRailWindowMove(windowId: Long, x: Int, y: Int, w: Int, h: Int) {}
    override fun OnRailWindowHide(windowId: Long) {}
    override fun OnRailWindowDestroy(windowId: Long) {}
    override fun OnRailSessionEnd() {}
    override fun OnRailMonitoredDesktop(windowIds: LongArray?, activeWindowId: Long) {}
}
