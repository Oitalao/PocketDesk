package br.italo.pocketdesk

import kotlin.math.abs

/** O que os gestos pedem ao computador; quem manda de verdade é a [SessaoActivity]. */
interface SaidaGestos {
    /** Evento de mouse do RDP (PTR_*), na posição do Windows. */
    fun mouse(x: Int, y: Int, flags: Int)
    /** Toque de verdade (RDPEI), usado só para rolar. */
    fun toque(tipo: Int, dedo: Int, x: Int, y: Int)
    fun roda(x: Int, y: Int, horizontal: Boolean, positivo: Boolean)
    /** Liga (ou desliga) o relógio do "segurar"; ao vencer, chamar [Gestos.segurou]. */
    fun agendarSegurar(ligar: Boolean)
    fun vibrar()
}

/**
 * O dedo faz o que o mouse do PC faz (sem Android aqui; testado em GestosTest.kt):
 *  - toque = clique; dois toques seguidos = clique duplo;
 *  - segurar e soltar = botão direito;
 *  - segurar e arrastar = arrastar com o botão esquerdo (mover janela, escolher vários
 *    arquivos com o retângulo, levar arquivos de uma pasta a outra, selecionar texto);
 *  - arrastar direto = rolar (toque de verdade no Windows, rodinha onde não há toque).
 * Clique e arrasto vão como MOUSE: é o que a tela segura do UAC, o console e os sites feitos
 * para computador entendem (toque de verdade não abre o menu da mensagem do WhatsApp Web nem
 * arrasta arquivo).
 */
class Gestos(
    private val folga: Int,
    private val passoRoda: Int,
    private val raioDuplo: Int,
    private val s: SaidaGestos,
) {
    companion object {
        const val PTR_MOVE = 0x0800
        const val PTR_DOWN = 0x8000
        const val PTR_B1 = 0x1000
        const val PTR_B2 = 0x2000
        const val SEGURAR_MS = 450L
        const val DUPLO_MS = 500L
    }

    enum class Estado { NADA, ESPERA, ROLA, SEGURA, ARRASTA }

    var estado = Estado.NADA
        private set

    /** O servidor aceita toque de verdade (Windows): a rolagem vai por ele, que desliza macio. */
    var temToque = false

    private var x0 = 0; private var y0 = 0
    private var xu = 0; private var yu = 0
    private var rodaX = 0; private var rodaY = 0
    private var rolaComToque = false
    private var dedoAtual = 0
    private var cliqueEm = -DUPLO_MS * 2
    private var cliqueX = 0; private var cliqueY = 0

    private fun longe(x: Int, y: Int) = abs(x - x0) > folga || abs(y - y0) > folga

    fun evento(tipo: Int, dedo: Int, x: Int, y: Int, agora: Long) {
        when (tipo) {
            SessaoActivity.TOQUE_DESCE -> {
                soltar()
                estado = Estado.ESPERA
                dedoAtual = dedo
                x0 = x; y0 = y; xu = x; yu = y; rodaX = x; rodaY = y
                // O ponteiro vai para baixo do dedo na hora: o que aparece "ao passar o mouse" aparece.
                s.mouse(x, y, PTR_MOVE)
                s.agendarSegurar(true)
            }
            SessaoActivity.TOQUE_MOVE -> {
                when (estado) {
                    Estado.ESPERA -> if (longe(x, y)) {
                        s.agendarSegurar(false)
                        estado = Estado.ROLA
                        rolaComToque = temToque
                        if (rolaComToque) {
                            s.toque(SessaoActivity.TOQUE_DESCE, dedo, x0, y0)
                            s.toque(SessaoActivity.TOQUE_MOVE, dedo, x, y)
                        } else rodar(x, y)
                    }
                    Estado.ROLA -> if (rolaComToque) s.toque(SessaoActivity.TOQUE_MOVE, dedo, x, y) else rodar(x, y)
                    Estado.SEGURA -> if (longe(x, y)) {
                        estado = Estado.ARRASTA
                        s.mouse(x0, y0, PTR_DOWN or PTR_B1)
                        s.mouse(x, y, PTR_MOVE)
                    }
                    Estado.ARRASTA -> s.mouse(x, y, PTR_MOVE)
                    Estado.NADA -> {}
                }
                xu = x; yu = y
            }
            SessaoActivity.TOQUE_SOBE -> {
                s.agendarSegurar(false)
                val e = estado
                estado = Estado.NADA
                when (e) {
                    Estado.ESPERA -> clique(x0, y0, agora)
                    Estado.ROLA -> if (rolaComToque) s.toque(SessaoActivity.TOQUE_SOBE, dedo, x, y)
                    Estado.SEGURA -> botaoDireito(x0, y0)
                    Estado.ARRASTA -> { s.mouse(x, y, PTR_MOVE); s.mouse(x, y, PTR_B1) }
                    Estado.NADA -> {}
                }
            }
            SessaoActivity.TOQUE_CANCELA -> {
                val e = estado
                val rolava = rolaComToque
                soltar()
                if (e == Estado.ROLA && rolava) s.toque(SessaoActivity.TOQUE_CANCELA, dedo, x, y)
            }
        }
    }

    /** O relógio do "segurar" venceu com o dedo parado. */
    fun segurou() {
        if (estado != Estado.ESPERA) return
        estado = Estado.SEGURA
        s.vibrar()
    }

    fun botaoDireito(x: Int, y: Int) {
        s.mouse(x, y, PTR_MOVE)
        s.mouse(x, y, PTR_DOWN or PTR_B2)
        s.mouse(x, y, PTR_B2)
    }

    /** O gesto foi interrompido com a sessão viva (app indo para segundo plano): solta o botão
     *  do mouse ou encerra o toque no computador, para nada ficar preso lá. */
    fun cancelar() = evento(SessaoActivity.TOQUE_CANCELA, dedoAtual, xu, yu, 0)

    /** A sessão caiu (não há como mandar nada): só esquece o gesto. */
    fun parar() {
        s.agendarSegurar(false)
        estado = Estado.NADA
    }

    /** Encerra o gesto atual; se estava arrastando, solta o botão onde o dedo estava. */
    private fun soltar() {
        s.agendarSegurar(false)
        if (estado == Estado.ARRASTA) s.mouse(xu, yu, PTR_B1)
        estado = Estado.NADA
    }

    /** O segundo toque de um clique duplo cai no mesmo ponto do primeiro (o dedo nunca acerta
     *  o mesmo pixel, e o Windows só conta clique duplo no mesmo lugar). */
    private fun clique(x: Int, y: Int, agora: Long) {
        var cx = x; var cy = y
        if (agora - cliqueEm <= DUPLO_MS && abs(x - cliqueX) <= raioDuplo && abs(y - cliqueY) <= raioDuplo) {
            cx = cliqueX; cy = cliqueY
        }
        cliqueEm = agora; cliqueX = cx; cliqueY = cy
        s.mouse(cx, cy, PTR_MOVE)
        s.mouse(cx, cy, PTR_DOWN or PTR_B1)
        s.mouse(cx, cy, PTR_B1)
    }

    /** Sem toque de verdade (Linux/xrdp): o arrasto vira rodinha, no ponto onde o dedo desceu. */
    private fun rodar(x: Int, y: Int) {
        while (y - rodaY >= passoRoda) { s.roda(x0, y0, false, true); rodaY += passoRoda }
        while (rodaY - y >= passoRoda) { s.roda(x0, y0, false, false); rodaY -= passoRoda }
        while (x - rodaX >= passoRoda) { s.roda(x0, y0, true, false); rodaX += passoRoda }
        while (rodaX - x >= passoRoda) { s.roda(x0, y0, true, true); rodaX -= passoRoda }
    }
}
