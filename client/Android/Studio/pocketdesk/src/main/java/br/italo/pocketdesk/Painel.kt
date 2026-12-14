package br.italo.pocketdesk

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView

/**
 * Menu da sessão: um painel desenhado dentro da própria janela, e não um diálogo do Android.
 * O diálogo tirava o foco da sessão e fazia as barras do sistema aparecerem e sumirem, a lista
 * pulava debaixo do dedo e o toque caía no item vizinho ("Teclado" virava "Segurar o Ctrl").
 * Aqui os alvos são grandes (no mínimo 56 dp), separados, e nada se mexe enquanto se toca.
 */
class Painel(private val a: Activity, private val raiz: FrameLayout) {

    /** Um botão do painel. [fica] = o painel continua aberto depois do toque (teclas repetidas). */
    class Item(
        val titulo: String,
        val detalhe: String? = null,
        val ligado: Boolean = false,
        val fica: Boolean = false,
        val acao: () -> Unit,
    )

    private var veu: FrameLayout? = null
    val aberto get() = veu != null

    private val corBotao = Color.parseColor("#272C37")
    private val corPerigo = Color.parseColor("#C8373B")

    private fun dp(v: Int) = Ui.dp(a, v)

    // ------------------------------------------------------------------ montagem

    /** Conteúdo do painel, montado a cada abertura (o estado do Ctrl/Shift muda). */
    inner class Conteudo internal constructor(val coluna: LinearLayout) {
        fun secao(nome: String) {
            coluna.addView(Ui.texto(a, nome.uppercase(), 12f, Ui.TEXTO_FRACO, negrito = true).apply {
                letterSpacing = 0.08f
                setPadding(dp(6), dp(18), 0, dp(8))
            })
        }

        /** Botões em grade; null = espaço vazio (ex.: dos lados da seta para cima). */
        fun grade(colunas: Int, itens: List<Item?>, compacto: Boolean = false) {
            itens.chunked(colunas).forEach { linha ->
                val l = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
                for (i in 0 until colunas) {
                    val it = linha.getOrNull(i)
                    val v: View = if (it == null) Space(a) else botao(it, compacto)
                    l.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        setMargins(dp(4), dp(4), dp(4), dp(4))
                    })
                }
                coluna.addView(l)
            }
        }
    }

    private fun fundo(cor: Int, raio: Int) = RippleDrawable(
        ColorStateList.valueOf(Color.argb(60, 255, 255, 255)),
        GradientDrawable().apply { setColor(cor); cornerRadius = dp(raio).toFloat() },
        null,
    )

    private fun botao(it: Item, compacto: Boolean): View {
        val caixa = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (compacto) Gravity.CENTER else Gravity.CENTER_VERTICAL or Gravity.START
            minimumHeight = dp(if (compacto) 56 else 64)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = fundo(if (it.ligado) Ui.LARANJA else corBotao, 16)
            isClickable = true
            contentDescription = listOfNotNull(it.titulo, it.detalhe).joinToString(", ")
        }
        val simbolo = it.titulo.length == 1 // setas: maiores, para se verem de longe
        caixa.addView(Ui.texto(a, it.titulo, if (simbolo) 26f else if (compacto) 18f else 16f, negrito = true).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            if (compacto) gravity = Gravity.CENTER
        })
        it.detalhe?.let { d ->
            caixa.addView(Ui.texto(a, d, 12.5f, if (it.ligado) Color.WHITE else Ui.TEXTO_FRACO).apply {
                maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, 0)
            })
        }
        caixa.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (!it.fica) fechar()
            it.acao()
        }
        return caixa
    }

    /** ScrollView que não passa de uma altura máxima (o painel nunca cobre a tela toda). */
    private class Rolagem(a: Activity, val maxima: () -> Int) : ScrollView(a) {
        override fun onMeasure(w: Int, h: Int) {
            val limite = maxima()
            val novo = if (limite > 0) MeasureSpec.makeMeasureSpec(
                minOf(limite, MeasureSpec.getSize(h).takeIf { it > 0 } ?: limite), MeasureSpec.AT_MOST) else h
            super.onMeasure(w, novo)
        }
    }

    // ------------------------------------------------------------------ abrir e fechar

    /**
     * Abre o painel. [titulo] e [desconectar] ficam fixos no alto (sempre à vista, sem rolar);
     * [baixo] = altura do teclado do Android, para o painel ficar acima dele.
     */
    fun abrir(titulo: String, subtitulo: String, baixo: Int, desconectar: () -> Unit, montar: Conteudo.() -> Unit) {
        if (aberto) return
        val v = FrameLayout(a).apply {
            setBackgroundColor(Color.argb(150, 0, 0, 0))
            isClickable = true // nada passa para a tela do computador
            setOnClickListener { fechar() }
            alpha = 0f
        }

        val cartao = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true // toque no cartão não fecha
            background = GradientDrawable().apply {
                setColor(Ui.CARTAO)
                val r = dp(24).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            setPadding(dp(14), dp(10), dp(14), dp(20))
        }

        // Alça (indica que é um painel que se fecha tocando fora).
        cartao.addView(View(a).apply {
            background = GradientDrawable().apply { setColor(Color.parseColor("#4A5161")); cornerRadius = dp(3).toFloat() }
        }, LinearLayout.LayoutParams(dp(40), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(10) })

        // Cabeçalho: nome do computador e o Desconectar, grande e separado de tudo.
        val cab = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, 0, dp(4))
        }
        val nomes = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        nomes.addView(Ui.texto(a, titulo, 20f, negrito = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        nomes.addView(Ui.texto(a, subtitulo, 13f, Ui.TEXTO_FRACO))
        cab.addView(nomes, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        cab.addView(TextView(a).apply {
            text = "Desconectar"
            setTextColor(Color.WHITE)
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(18), 0, dp(18), 0)
            background = fundo(corPerigo, 24)
            setOnClickListener { b ->
                b.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                fechar(); desconectar()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(4) // alinhado com a borda dos botões de baixo
        })
        cartao.addView(cab)

        val coluna = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        Conteudo(coluna).montar()
        val rolagem = Rolagem(a) { ((raiz.height - baixo) * 0.82f).toInt() - dp(90) }.apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(coluna)
        }
        cartao.addView(rolagem)

        val largura = minOf(raiz.width, dp(520)).takeIf { it > 0 } ?: ViewGroup.LayoutParams.MATCH_PARENT
        v.addView(cartao, FrameLayout.LayoutParams(largura, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = baixo })

        veu = v
        raiz.addView(v, FrameLayout.LayoutParams(-1, -1))
        v.animate().alpha(1f).setDuration(140).start()
        cartao.translationY = dp(80).toFloat()
        cartao.animate().translationY(0f).setDuration(180).start()
    }

    fun fechar() {
        val v = veu ?: return
        veu = null
        v.animate().alpha(0f).setDuration(120).withEndAction { raiz.removeView(v) }.start()
    }
}
