package br.italo.pocketdesk

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AtualizacaoTest {
    @Test fun comparaVersoes() {
        assertTrue(Atualizacao.maisNova("1.5.1", "1.5.0"))
        assertTrue(Atualizacao.maisNova("1.10.0", "1.9"))
        assertTrue(Atualizacao.maisNova("2.0", "1.5.0"))
        assertFalse(Atualizacao.maisNova("1.5.0", "1.5.0"))
        assertFalse(Atualizacao.maisNova("1.5", "1.5.0"))
        assertFalse(Atualizacao.maisNova("1.4.9", "1.5.0"))
        assertFalse(Atualizacao.maisNova("1.5.0-beta", "1.5.0"))
    }
}
