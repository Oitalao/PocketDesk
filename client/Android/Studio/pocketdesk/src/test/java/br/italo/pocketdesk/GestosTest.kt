package br.italo.pocketdesk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GestosTest {
    private val D = SessaoActivity.TOQUE_DESCE
    private val M = SessaoActivity.TOQUE_MOVE
    private val S = SessaoActivity.TOQUE_SOBE
    private val C = SessaoActivity.TOQUE_CANCELA
    private val MOVE = Gestos.PTR_MOVE
    private val B1D = Gestos.PTR_DOWN or Gestos.PTR_B1
    private val B1U = Gestos.PTR_B1
    private val B2D = Gestos.PTR_DOWN or Gestos.PTR_B2
    private val B2U = Gestos.PTR_B2

    private class Saida : SaidaGestos {
        val log = mutableListOf<String>()
        var relogio = false
        var vibrou = 0
        override fun mouse(x: Int, y: Int, flags: Int) { log.add("m $x $y $flags") }
        override fun toque(tipo: Int, dedo: Int, x: Int, y: Int) { log.add("t $tipo $dedo $x $y") }
        override fun roda(x: Int, y: Int, horizontal: Boolean, positivo: Boolean) { log.add("r $x $y $horizontal $positivo") }
        override fun agendarSegurar(ligar: Boolean) { relogio = ligar }
        override fun vibrar() { vibrou++ }
    }

    private fun novo(toque: Boolean = true): Pair<Gestos, Saida> {
        val s = Saida()
        return Gestos(10, 28, 24, s).apply { temToque = toque } to s
    }

    @Test fun toqueViraCliqueDeMouse() {
        val (g, s) = novo()
        g.evento(D, 0, 100, 200, 0)
        assertTrue(s.relogio)
        g.evento(M, 0, 103, 204, 10) // tremor do dedo não é arrasto
        g.evento(S, 0, 103, 204, 80)
        assertEquals(listOf("m 100 200 $MOVE", "m 100 200 $MOVE", "m 100 200 $B1D", "m 100 200 $B1U"), s.log)
        assertEquals(false, s.relogio)
        assertEquals(Gestos.Estado.NADA, g.estado)
    }

    @Test fun doisToquesCaemNoMesmoPonto() {
        val (g, s) = novo()
        g.evento(D, 0, 100, 200, 0); g.evento(S, 0, 100, 200, 60)
        s.log.clear()
        g.evento(D, 0, 112, 190, 250); g.evento(S, 0, 112, 190, 300)
        // o segundo clique vai em 100,200, não em 112,190
        assertEquals(listOf("m 112 190 $MOVE", "m 100 200 $MOVE", "m 100 200 $B1D", "m 100 200 $B1U"), s.log)
        s.log.clear()
        // longe no tempo: clique novo, no ponto novo
        g.evento(D, 0, 110, 195, 2000); g.evento(S, 0, 110, 195, 2050)
        assertEquals("m 110 195 $B1D", s.log[2])
        s.log.clear()
        // longe no espaço: também
        g.evento(D, 0, 300, 195, 2100); g.evento(S, 0, 300, 195, 2150)
        assertEquals("m 300 195 $B1D", s.log[2])
    }

    @Test fun segurarESoltarEhBotaoDireito() {
        val (g, s) = novo()
        g.evento(D, 0, 50, 60, 0)
        g.segurou()
        assertEquals(1, s.vibrou)
        g.evento(S, 0, 52, 61, 700)
        assertEquals(listOf("m 50 60 $MOVE", "m 50 60 $MOVE", "m 50 60 $B2D", "m 50 60 $B2U"), s.log)
    }

    @Test fun segurarEArrastarSeguraOBotaoEsquerdo() {
        val (g, s) = novo()
        g.evento(D, 0, 50, 60, 0)
        g.segurou()
        g.evento(M, 0, 55, 62, 500) // ainda dentro da folga
        g.evento(M, 0, 90, 60, 520)
        g.evento(M, 0, 200, 300, 540)
        g.evento(S, 0, 210, 310, 600)
        assertEquals(
            listOf("m 50 60 $MOVE", "m 50 60 $B1D", "m 90 60 $MOVE", "m 200 300 $MOVE", "m 210 310 $MOVE", "m 210 310 $B1U"),
            s.log,
        )
        assertTrue(s.log.none { it.startsWith("t ") }) // nada de toque de verdade no arrasto
    }

    @Test fun arrastarDiretoRolaComToqueDeVerdade() {
        val (g, s) = novo(toque = true)
        g.evento(D, 3, 100, 500, 0)
        g.evento(M, 3, 100, 470, 20)
        g.evento(M, 3, 100, 400, 40)
        g.evento(S, 3, 100, 380, 60)
        assertEquals(
            listOf("m 100 500 $MOVE", "t $D 3 100 500", "t $M 3 100 470", "t $M 3 100 400", "t $S 3 100 380"),
            s.log,
        )
        assertEquals(false, s.relogio)
        g.segurou() // relógio atrasado não muda nada
        assertEquals(0, s.vibrou)
    }

    @Test fun arrastarDiretoSemToqueViraRodinha() {
        val (g, s) = novo(toque = false)
        g.evento(D, 0, 100, 500, 0)
        g.evento(M, 0, 100, 560, 20) // dedo desce 60: duas voltas para cima
        g.evento(M, 0, 100, 440, 40) // sobe 120 dali: volta ao zero e mais duas para baixo
        g.evento(S, 0, 100, 440, 60)
        assertEquals(
            listOf(
                "m 100 500 $MOVE",
                "r 100 500 false true", "r 100 500 false true",
                "r 100 500 false false", "r 100 500 false false", "r 100 500 false false", "r 100 500 false false",
            ),
            s.log,
        )
    }

    @Test fun segundoDedoSoltaOBotaoENaoClica() {
        val (g, s) = novo()
        g.evento(D, 0, 50, 60, 0)
        g.segurou()
        g.evento(M, 0, 150, 160, 500)
        s.log.clear()
        g.evento(C, 0, 150, 160, 520)
        assertEquals(listOf("m 150 160 $B1U"), s.log)
        assertEquals(Gestos.Estado.NADA, g.estado)

        // cancelado antes de qualquer coisa: nem clique, nem botão direito
        val (g2, s2) = novo()
        g2.evento(D, 0, 10, 10, 0)
        g2.evento(C, 0, 10, 10, 30)
        g2.evento(S, 0, 10, 10, 40)
        assertEquals(listOf("m 10 10 $MOVE"), s2.log)

        // rolagem por toque cancelada: o Windows é avisado
        val (g3, s3) = novo()
        g3.evento(D, 1, 10, 10, 0)
        g3.evento(M, 1, 10, 80, 10)
        g3.evento(C, 1, 10, 80, 20)
        assertEquals("t $C 1 10 80", s3.log.last())
    }

    @Test fun cancelarSoltaOQueEstavaPreso() {
        // arrastando com o botão: solta onde o dedo estava
        val (g, s) = novo()
        g.evento(D, 0, 50, 60, 0); g.segurou(); g.evento(M, 0, 150, 160, 500)
        s.log.clear()
        g.cancelar()
        assertEquals(listOf("m 150 160 $B1U"), s.log)
        // rolando por toque: o contato é encerrado, com o mesmo dedo
        val (g2, s2) = novo()
        g2.evento(D, 4, 10, 10, 0); g2.evento(M, 4, 10, 90, 10)
        g2.cancelar()
        assertEquals("t $C 4 10 90", s2.log.last())
        // sem gesto: nada
        val (g3, s3) = novo()
        g3.cancelar()
        assertTrue(s3.log.isEmpty())
    }

    @Test fun pararNaoMandaNada() {
        val (g, s) = novo()
        g.evento(D, 0, 10, 10, 0)
        s.log.clear()
        g.parar()
        g.evento(M, 0, 100, 100, 10)
        g.evento(S, 0, 100, 100, 20)
        assertTrue(s.log.isEmpty())
        assertEquals(false, s.relogio)
    }
}
