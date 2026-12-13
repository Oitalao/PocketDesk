package br.italo.pocketdesk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RegrasTest {
    private fun conexao(t: Int) = (2 shl 16) or t
    private fun errinfo(t: Int) = (1 shl 16) or t

    @Test fun escalasIguaisNoCadastroENaSessao() {
        // 300% gravado no cadastro tem de aparecer marcado no menu da sessão (antes marcava "Automático").
        assertEquals(7, Escalas.indice(300))
        assertEquals("300%", Escalas.nome(Escalas.opcoes(300)[Escalas.indice(300)]))
        assertEquals(0, Escalas.indice(0))
        assertEquals("Automático", Escalas.nome(0))
        assertEquals(8, Escalas.indice(350))
        // valor fora da lista (versão antiga) entra na ordem e fica marcado
        val o = Escalas.opcoes(125)
        assertEquals(125, o[Escalas.indice(125)])
        assertEquals(listOf(0, 125, 150), o.take(3))
    }

    @Test fun areaTransferenciaLimite() {
        assertTrue(AreaTransferencia.cabe("x".repeat(AreaTransferencia.MAXIMO)))
        assertFalse(AreaTransferencia.cabe("x".repeat(AreaTransferencia.MAXIMO + 1)))
        assertFalse(AreaTransferencia.cabe("x".repeat(600_000))) // o tamanho que derrubava o app
    }

    @Test fun causasDeErro() {
        assertEquals(CausaErro.SENHA, Erros.causa(conexao(0x14))) // LOGON_FAILURE
        assertEquals(CausaErro.SENHA, Erros.causa(conexao(0x15))) // WRONG_PASSWORD
        assertEquals(CausaErro.CONTA_BLOQUEADA, Erros.causa(conexao(0x18)))
        assertEquals(CausaErro.CONTA_RESTRITA, Erros.causa(conexao(0x0E)))
        assertEquals(CausaErro.INALCANCAVEL, Erros.causa(conexao(0x06))) // CONNECT_FAILED
        assertEquals(CausaErro.INALCANCAVEL, Erros.causa(conexao(0x05))) // DNS
        assertEquals(CausaErro.INALCANCAVEL, Erros.causa(conexao(0x0D))) // transporte
        assertEquals(CausaErro.RECUSADA, Erros.causa(conexao(0x16))) // ACCESS_DENIED
        assertEquals(CausaErro.RECUSADA, Erros.causa(errinfo(0x07))) // SERVER_DENIED_CONNECTION
        assertEquals(CausaErro.OUTRO_LUGAR, Erros.causa(errinfo(0x05)))
        assertEquals(CausaErro.ENCERRADA_NO_COMPUTADOR, Erros.causa(errinfo(0x0C)))
        assertEquals(CausaErro.CANCELADA, Erros.causa(conexao(0x0B)))
        assertEquals(CausaErro.DESCONHECIDA, Erros.causa(0))
        for (c in CausaErro.values()) {
            val (t, m) = Erros.mensagem(c, "Notebook")
            assertTrue(t.isNotBlank() && m.isNotBlank())
        }
        assertTrue(Erros.mensagem(CausaErro.SENHA, "Notebook").second.contains("Corrigir a senha"))
    }

    @Test fun tecladoFisicoPorPosicao() {
        val e = TecladoFisico.EXT
        // pelo código do Linux (teclado físico de verdade)
        assertEquals(0x1D, TecladoFisico.scancode(29, 113)) // Ctrl esquerdo
        assertEquals(0x1D or e, TecladoFisico.scancode(97, 114)) // Ctrl direito
        assertEquals(0x38, TecladoFisico.scancode(56, 57)) // Alt
        assertEquals(0x38 or e, TecladoFisico.scancode(100, 58)) // AltGr
        assertEquals(0x2A, TecladoFisico.scancode(42, 59)) // Shift
        assertEquals(0x5B or e, TecladoFisico.scancode(125, 117)) // Windows
        assertEquals(0x01, TecladoFisico.scancode(1, 111)) // Esc
        assertEquals(0x0F, TecladoFisico.scancode(15, 61)) // Tab
        assertEquals(0x3B, TecladoFisico.scancode(59, 131)) // F1
        assertEquals(0x3E, TecladoFisico.scancode(62, 134)) // F4 (Alt+F4)
        assertEquals(0x58, TecladoFisico.scancode(88, 142)) // F12
        assertEquals(0x52 or e, TecladoFisico.scancode(110, 124)) // Insert
        assertEquals(0x53 or e, TecladoFisico.scancode(111, 112)) // Delete
        assertEquals(0x47 or e, TecladoFisico.scancode(102, 122)) // Home
        assertEquals(0x4F or e, TecladoFisico.scancode(107, 123)) // End
        assertEquals(0x49 or e, TecladoFisico.scancode(104, 92)) // PgUp
        assertEquals(0x51 or e, TecladoFisico.scancode(109, 93)) // PgDn
        assertEquals(0x48 or e, TecladoFisico.scancode(103, 19)) // seta acima
        assertEquals(0x4B or e, TecladoFisico.scancode(105, 21)) // seta esquerda
        assertEquals(0x2E, TecladoFisico.scancode(46, 31)) // C (Ctrl+C)
        assertEquals(0x27, TecladoFisico.scancode(39, 74)) // Ç no ABNT2 (posição do ";")
        assertEquals(0x73, TecladoFisico.scancode(89, 0)) // "/?" do ABNT2
        assertEquals(0x47, TecladoFisico.scancode(71, 151)) // 7 do numérico (não estendida)
        assertEquals(0x1C or e, TecladoFisico.scancode(96, 160)) // Enter do numérico
        assertEquals(0x35 or e, TecladoFisico.scancode(98, 154)) // "/" do numérico
        assertEquals(0x7E, TecladoFisico.scancode(121, 159)) // "." do numérico ABNT2
        // sem scancode: pelo código do Android
        assertEquals(0x1D, TecladoFisico.scancode(0, 113))
        assertEquals(0x1E, TecladoFisico.scancode(0, 29)) // A
        assertEquals(0x2C, TecladoFisico.scancode(0, 54)) // Z
        assertEquals(0x0B, TecladoFisico.scancode(0, 7)) // 0
        assertEquals(0x02, TecladoFisico.scancode(0, 8)) // 1
        assertEquals(0x57, TecladoFisico.scancode(0, 141)) // F11
        assertNull(TecladoFisico.scancode(0, 24)) // volume: não é do teclado
        // os 8 modificadores que são soltos ao perder o foco
        assertEquals(8, TecladoFisico.modificadores.toSet().size)
    }
}
