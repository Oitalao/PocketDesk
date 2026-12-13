package br.italo.pocketdesk

/**
 * Teclado de verdade pelo RDP: cada caractere vira as teclas físicas (scancode) que o produzem
 * no layout do Windows, com Shift e tecla morta para os acentos. O Unicode do RDP chega ao
 * Windows como VK_PACKET, que o PowerShell (PSReadLine) descarta; tecla de verdade todo
 * programa aceita, inclusive console elevado e a tela segura do UAC.
 *
 * As tabelas foram GERADAS pelo próprio Windows (ToUnicodeEx sobre KBDBR.DLL e KBDUS.DLL, sem
 * AltGr, só teclas comuns e teclas mortas), não digitadas à mão. ABNT (00000416) e ABNT2
 * (00010416) usam a mesma KBDBR.DLL e deram tabelas idênticas. Formato: "CCCC:t[,t]" com o
 * código do caractere em hexa e cada toque "SS" (scancode) ou "SSS" com S na frente = com Shift.
 * Caractere fora da tabela (emoji, ª º § etc.) vai pelo Unicode, como antes.
 */
object Teclas {
    /** Toque: scancode nos 8 bits de baixo; este bit = Shift junto. */
    const val SHIFT = 0x100

    private const val BR = "0020:39 0021:S02 0022:S29 0023:S04 0024:S05 0025:S06 0026:S08 0027:29 0028:S0A 0029:S0B 002A:S09 002B:S0D 002C:33 002D:0C 002E:34 002F:73 0030:0B 0031:02 0032:03 0033:04 0034:05 0035:06 0036:07 0037:08 0038:09 0039:0A 003A:S35 003B:35 003C:S33 003D:0D 003E:S34 003F:S73 0040:S03 0041:S1E 0042:S30 0043:S2E 0044:S20 0045:S12 0046:S21 0047:S22 0048:S23 0049:S17 004A:S24 004B:S25 004C:S26 004D:S32 004E:S31 004F:S18 0050:S19 0051:S10 0052:S13 0053:S1F 0054:S14 0055:S16 0056:S2F 0057:S11 0058:S2D 0059:S15 005A:S2C 005B:1B 005C:56 005D:2B 005E:S28,39 005F:S0C 0060:S1A,39 0061:1E 0062:30 0063:2E 0064:20 0065:12 0066:21 0067:22 0068:23 0069:17 006A:24 006B:25 006C:26 006D:32 006E:31 006F:18 0070:19 0071:10 0072:13 0073:1F 0074:14 0075:16 0076:2F 0077:11 0078:2D 0079:15 007A:2C 007B:S1B 007C:S56 007D:S2B 007E:28,39 00A8:S07,39 00B4:1A,39 00C0:S1A,S1E 00C1:1A,S1E 00C2:S28,S1E 00C3:28,S1E 00C4:S07,S1E 00C7:S27 00C8:S1A,S12 00C9:1A,S12 00CA:S28,S12 00CB:S07,S12 00CC:S1A,S17 00CD:1A,S17 00CE:S28,S17 00CF:S07,S17 00D1:28,S31 00D2:S1A,S18 00D3:1A,S18 00D4:S28,S18 00D5:28,S18 00D6:S07,S18 00D9:S1A,S16 00DA:1A,S16 00DB:S28,S16 00DC:S07,S16 00DD:1A,S15 00E0:S1A,1E 00E1:1A,1E 00E2:S28,1E 00E3:28,1E 00E4:S07,1E 00E7:27 00E8:S1A,12 00E9:1A,12 00EA:S28,12 00EB:S07,12 00EC:S1A,17 00ED:1A,17 00EE:S28,17 00EF:S07,17 00F1:28,31 00F2:S1A,18 00F3:1A,18 00F4:S28,18 00F5:28,18 00F6:S07,18 00F9:S1A,16 00FA:1A,16 00FB:S28,16 00FC:S07,16 00FD:1A,15 00FF:S07,15"

    private const val US = "0020:39 0021:S02 0022:S28 0023:S04 0024:S05 0025:S06 0026:S08 0027:28 0028:S0A 0029:S0B 002A:S09 002B:S0D 002C:33 002D:0C 002E:34 002F:35 0030:0B 0031:02 0032:03 0033:04 0034:05 0035:06 0036:07 0037:08 0038:09 0039:0A 003A:S27 003B:27 003C:S33 003D:0D 003E:S34 003F:S35 0040:S03 0041:S1E 0042:S30 0043:S2E 0044:S20 0045:S12 0046:S21 0047:S22 0048:S23 0049:S17 004A:S24 004B:S25 004C:S26 004D:S32 004E:S31 004F:S18 0050:S19 0051:S10 0052:S13 0053:S1F 0054:S14 0055:S16 0056:S2F 0057:S11 0058:S2D 0059:S15 005A:S2C 005B:1A 005C:2B 005D:1B 005E:S07 005F:S0C 0060:29 0061:1E 0062:30 0063:2E 0064:20 0065:12 0066:21 0067:22 0068:23 0069:17 006A:24 006B:25 006C:26 006D:32 006E:31 006F:18 0070:19 0071:10 0072:13 0073:1F 0074:14 0075:16 0076:2F 0077:11 0078:2D 0079:15 007A:2C 007B:S1A 007C:S2B 007D:S1B 007E:S29"

    /**
     * Scancode -> código de tecla (VK) que o JNI do FreeRDP converte de volta para o MESMO
     * scancode (GetVirtualScanCodeFromVirtualKeyCode, teclado tipo 4). Conferido contra a
     * tabela KBD4T do WinPR. 0x2A = Shift esquerdo.
     */
    private const val VKS = "02:31 03:32 04:33 05:34 06:35 07:36 08:37 09:38 0A:39 0B:30 0C:BD 0D:BB " +
        "10:51 11:57 12:45 13:52 14:54 15:59 16:55 17:49 18:4F 19:50 1A:DB 1B:DD " +
        "1E:41 1F:53 20:44 21:46 22:47 23:48 24:4A 25:4B 26:4C 27:BA 28:DE 29:C0 2A:A0 " +
        "2B:DC 2C:5A 2D:58 2E:43 2F:56 30:42 31:4E 32:4D 33:BC 34:BE 35:BF 39:20 56:E2 73:C1"

    val vkDoScancode: Map<Int, Int> = VKS.split(' ').associate { e ->
        val (s, v) = e.split(':'); s.toInt(16) to v.toInt(16)
    }

    private fun ler(dados: String): Map<Char, IntArray> = dados.split(' ').associate { e ->
        val (c, toques) = e.split(':')
        c.toInt(16).toChar() to toques.split(',').map { t ->
            if (t[0] == 'S') t.substring(1).toInt(16) or SHIFT else t.toInt(16)
        }.toIntArray()
    }

    val br: Map<Char, IntArray> by lazy { ler(BR) }
    val us: Map<Char, IntArray> by lazy { ler(US) }

    /**
     * Tabela do layout informado pelo ajudante (KLID, ex.: "00010416"). Sem informação, vale o
     * ABNT2, que é o layout pedido na conexão (/kbd:layout). Layout desconhecido: null (tudo
     * pelo Unicode, como antes, para não trocar símbolo).
     */
    fun tabela(klid: String?): Map<Char, IntArray>? = when (klid?.uppercase()) {
        null, "", "00010416", "00000416" -> br
        "00000409" -> us
        else -> null
    }
}
