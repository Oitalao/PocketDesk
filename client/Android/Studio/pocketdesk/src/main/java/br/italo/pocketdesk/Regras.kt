package br.italo.pocketdesk

/*
 * Regras sem Android (testadas em src/test/.../RegrasTest.kt): tamanho das letras, causa de
 * erro do FreeRDP, limite da área de transferência e o mapa do teclado físico.
 */

/** Opções de "Tamanho das letras": as MESMAS no cadastro e no menu da sessão. */
object Escalas {
    /** 0 = automático; o resto é a escala do Windows em %. */
    val valores = intArrayOf(0, 150, 175, 200, 225, 250, 275, 300, 350)

    fun nome(v: Int) = if (v <= 0) "Automático" else "$v%"

    /** Lista de opções; um valor gravado que não está na lista (ex.: de versão antiga) entra no
     *  lugar certo, para aparecer marcado em vez de "Automático". */
    fun opcoes(atual: Int): IntArray =
        if (atual <= 0 || atual in valores) valores else (valores + atual).sorted().toIntArray()

    fun indice(atual: Int): Int = opcoes(atual).indexOf(if (atual <= 0) 0 else atual)
}

/** Área de transferência vinda do computador. */
object AreaTransferencia {
    /** Acima disso o Android pode derrubar o app (limite do Binder, ~1 MB); 200 mil caracteres
     *  em UTF-16 dão ~400 KB. */
    const val MAXIMO = 200_000

    fun cabe(texto: String) = texto.length <= MAXIMO
}

/** Causa provável de uma falha, pelo último erro do FreeRDP (freerdp/error.h). */
enum class CausaErro { SENHA, CONTA_BLOQUEADA, CONTA_RESTRITA, INALCANCAVEL, LIGANDO, RECUSADA, OUTRO_LUGAR, ENCERRADA_NO_COMPUTADOR, CANCELADA, DESCONHECIDA }

object Erros {
    private const val CLASSE_ERRINFO = 1
    private const val CLASSE_CONEXAO = 2

    fun causa(codigo: Int): CausaErro {
        val classe = (codigo ushr 16) and 0xFFFF
        val tipo = codigo and 0xFFFF
        return when (classe) {
            CLASSE_CONEXAO -> when (tipo) {
                0x09, 0x14, 0x15, 0x1B -> CausaErro.SENHA // autenticação, logon, senha errada, sem credencial
                0x18 -> CausaErro.CONTA_BLOQUEADA
                0x0E, 0x0F, 0x12, 0x13, 0x17, 0x19, 0x1A -> CausaErro.CONTA_RESTRITA // senha vencida, conta desativada...
                0x04, 0x05, 0x06, 0x07, 0x08, 0x0D, 0x11, 0x1C -> CausaErro.INALCANCAVEL // DNS, TCP, TLS, transporte, prazo
                0x1D -> CausaErro.LIGANDO
                0x0A, 0x0C, 0x10, 0x16, 0x1E -> CausaErro.RECUSADA // sem permissão, negociação, acesso negado
                0x0B -> CausaErro.CANCELADA
                else -> CausaErro.DESCONHECIDA
            }
            CLASSE_ERRINFO -> when (tipo) {
                0x05 -> CausaErro.OUTRO_LUGAR
                0x01, 0x02, 0x03, 0x04, 0x0B, 0x0C -> CausaErro.ENCERRADA_NO_COMPUTADOR // desconectada/saiu/ociosa
                0x07, 0x09, 0x0A -> CausaErro.RECUSADA
                else -> CausaErro.DESCONHECIDA
            }
            else -> CausaErro.DESCONHECIDA
        }
    }

    /** Título e texto para quem não é técnico: o que houve e o que fazer. */
    fun mensagem(c: CausaErro, nome: String): Pair<String, String> = when (c) {
        CausaErro.SENHA -> "Senha não aceita" to
            "O $nome recusou o usuário ou a senha.\n\nSe você trocou a senha da conta (no computador ou na conta Microsoft), toque em \"Corrigir a senha\" e digite a nova. Cuidado: depois de várias senhas erradas seguidas o Windows bloqueia a conta por um tempo."
        CausaErro.CONTA_BLOQUEADA -> "Conta bloqueada" to
            "O $nome bloqueou a conta depois de várias senhas erradas.\n\nEspere uns 15 minutos (o Windows desbloqueia sozinho) e tente de novo. Se a senha mudou, corrija-a antes, para não bloquear outra vez."
        CausaErro.CONTA_RESTRITA -> "Conta com restrição" to
            "O $nome aceitou a senha, mas a conta não pode entrar agora (senha vencida, conta desativada ou restrição de horário).\n\nIsso só se resolve no próprio computador."
        CausaErro.INALCANCAVEL -> "Computador fora de alcance" to
            "Não deu para falar com o $nome.\n\nEle pode estar desligado, dormindo ou sem internet, ou o Tailscale do celular está desligado. Confira o Tailscale no celular e tente de novo."
        CausaErro.LIGANDO -> "Computador ligando" to
            "O $nome ainda está ligando. Espere um minuto e tente de novo."
        CausaErro.RECUSADA -> "Sessão recusada" to
            "O $nome recusou a sessão (sem permissão de acesso remoto ou a área de trabalho remota foi desligada nele)."
        CausaErro.OUTRO_LUGAR -> "Sessão aberta em outro lugar" to
            "A sessão com o $nome foi aberta em outro aparelho ou no próprio computador."
        CausaErro.ENCERRADA_NO_COMPUTADOR -> "Sessão encerrada" to
            "A sessão foi encerrada pelo $nome (saída da conta, desconexão ou tempo sem uso)."
        CausaErro.CANCELADA -> "Conexão cancelada" to "A conexão foi cancelada."
        CausaErro.DESCONHECIDA -> "Não conectou" to
            "Não conectou ao $nome.\n\nConfira se ele está ligado e com o Tailscale ativo, e se o usuário e a senha estão certos."
    }
}

/**
 * Teclado físico (USB/Bluetooth): cada tecla vai pela POSIÇÃO real (scancode do PC, conjunto 1;
 * 0x100 = estendida), com descer e subir de verdade. Assim Ctrl, Alt, AltGr, Shift e Win
 * ficam presos enquanto se segura, e o layout quem aplica é o Windows.
 */
object TecladoFisico {
    const val EXT = 0x100

    /** Modificadores (soltos de propósito ao perder o foco ou reconectar). */
    val modificadores = intArrayOf(
        0x2A, 0x36, 0x1D, 0x1D or EXT, 0x38, 0x38 or EXT, 0x5B or EXT, 0x5C or EXT,
    )

    /**
     * Código de tecla do Linux (KeyEvent.getScanCode, igual ao do kernel) -> scancode do PC.
     * De 1 a 88 os dois são iguais (herança do teclado XT); acima disso, tabela.
     */
    fun doLinux(codigo: Int): Int? = when (codigo) {
        in 1..88 -> if (codigo == 84) null else codigo // 84 não existe no XT
        89 -> 0x73 // KEY_RO: tecla "/?" do ABNT2 ao lado do Shift direito
        96 -> 0x1C or EXT // Enter do numérico
        97 -> 0x1D or EXT // Ctrl direito
        98 -> 0x35 or EXT // "/" do numérico
        99 -> 0x37 or EXT // Print Screen
        100 -> 0x38 or EXT // Alt direito (AltGr)
        102 -> 0x47 or EXT // Home
        103 -> 0x48 or EXT // seta acima
        104 -> 0x49 or EXT // Page Up
        105 -> 0x4B or EXT // seta esquerda
        106 -> 0x4D or EXT // seta direita
        107 -> 0x4F or EXT // End
        108 -> 0x50 or EXT // seta abaixo
        109 -> 0x51 or EXT // Page Down
        110 -> 0x52 or EXT // Insert
        111 -> 0x53 or EXT // Delete
        117 -> 0x59 // "=" do numérico
        121 -> 0x7E // KEY_KPCOMMA: "." do numérico ABNT2
        124 -> 0x7D // KEY_YEN
        125 -> 0x5B or EXT // Windows esquerda (Meta)
        126 -> 0x5C or EXT // Windows direita
        127 -> 0x5D or EXT // tecla de menu (Compose)
        else -> null
    }

    /** Sem scancode (alguns teclados/emuladores mandam 0): pelo código de tecla do Android. */
    fun doAndroid(k: Int): Int? = when (k) {
        111 -> 0x01 // ESCAPE
        61 -> 0x0F // TAB
        66 -> 0x1C // ENTER
        160 -> 0x1C or EXT // NUMPAD_ENTER
        67 -> 0x0E // DEL (Backspace)
        112 -> 0x53 or EXT // FORWARD_DEL
        124 -> 0x52 or EXT // INSERT
        122 -> 0x47 or EXT // MOVE_HOME
        123 -> 0x4F or EXT // MOVE_END
        92 -> 0x49 or EXT // PAGE_UP
        93 -> 0x51 or EXT // PAGE_DOWN
        19 -> 0x48 or EXT // DPAD_UP
        20 -> 0x50 or EXT // DPAD_DOWN
        21 -> 0x4B or EXT // DPAD_LEFT
        22 -> 0x4D or EXT // DPAD_RIGHT
        59 -> 0x2A // SHIFT_LEFT
        60 -> 0x36 // SHIFT_RIGHT
        113 -> 0x1D // CTRL_LEFT
        114 -> 0x1D or EXT // CTRL_RIGHT
        57 -> 0x38 // ALT_LEFT
        58 -> 0x38 or EXT // ALT_RIGHT
        117 -> 0x5B or EXT // META_LEFT
        118 -> 0x5C or EXT // META_RIGHT
        115 -> 0x3A // CAPS_LOCK
        62 -> 0x39 // SPACE
        in 131..140 -> 0x3B + (k - 131) // F1..F10
        141 -> 0x57 // F11
        142 -> 0x58 // F12
        in 29..54 -> letras[k - 29] // A..Z
        in 7..16 -> if (k == 7) 0x0B else 0x01 + (k - 7) // 0..9
        else -> null
    }

    private val letras = intArrayOf(
        0x1E, 0x30, 0x2E, 0x20, 0x12, 0x21, 0x22, 0x23, 0x17, 0x24, 0x25, 0x26, 0x32,
        0x31, 0x18, 0x19, 0x10, 0x13, 0x1F, 0x14, 0x16, 0x2F, 0x11, 0x2D, 0x15, 0x2C,
    )

    fun scancode(codigoLinux: Int, codigoAndroid: Int): Int? =
        (if (codigoLinux > 0) doLinux(codigoLinux) else null) ?: doAndroid(codigoAndroid)
}
