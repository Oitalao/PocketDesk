package br.italo.pocketdesk

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.text.InputType
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection

/**
 * Mostra a tela do computador (1 pixel do Windows = 1 pixel do celular) e manda
 * toque e teclado de volta. Quem fala com o FreeRDP é a [SessaoActivity].
 */
class TelaView(ctx: Context, private val s: SessaoActivity) : View(ctx) {
    @Volatile var imagem: Bitmap? = null

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        setBackgroundColor(Color.BLACK)
    }

    // ---- Zoom local (pinça): só no celular; o Windows não fica sabendo ----
    var zoom = 1f
        private set
    var desX = 0f
        private set
    var desY = 0f
        private set
    private val pincel = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)

    /** Ponto da tela do celular -> ponto do Windows. */
    fun paraWindowsX(x: Float) = ((x - desX) / zoom).toInt()
    fun paraWindowsY(y: Float) = ((y - desY) / zoom).toInt()
    /** Ponto do Windows -> ponto da tela do celular. */
    fun paraTelaY(y: Int) = y * zoom + desY

    private fun limitar() {
        val bmp = imagem
        val w = (bmp?.width ?: width) * zoom
        val h = (bmp?.height ?: height) * zoom
        desX = desX.coerceIn(minOf(0f, width - w), 0f)
        desY = desY.coerceIn(minOf(0f, height - h), 0f)
    }

    override fun onDraw(canvas: Canvas) {
        // 1:1 (ou ampliada pela pinça), nunca esticada.
        val bmp = imagem ?: return
        val reto = zoom == 1f && desX == 0f && desY == 0f
        if (!reto) {
            canvas.save()
            canvas.translate(desX, desY)
            canvas.scale(zoom, zoom)
        }
        canvas.drawBitmap(bmp, 0f, 0f, if (reto) null else pincel)
        val c = cursor
        if (cursorVisivel && c != null) canvas.drawBitmap(c, (cursorX - cursorHX).toFloat(), (cursorY - cursorHY).toFloat(), null)
        if (!reto) canvas.restore()
    }

    // ---- Ponteiro do mouse: o RDP manda o desenho à parte; quem o põe na tela é o cliente ----
    @Volatile private var cursor: Bitmap? = null
    @Volatile private var cursorHX = 0
    @Volatile private var cursorHY = 0
    @Volatile private var cursorX = 0
    @Volatile private var cursorY = 0
    @Volatile private var cursorVisivel = false

    /** Desenho novo do ponteiro (pixels ARGB) ou null para nenhum. Vem da thread do FreeRDP. */
    fun cursorNovo(pixels: IntArray?, w: Int, h: Int, hotX: Int, hotY: Int) {
        cursor = try {
            if (pixels == null || w <= 0 || h <= 0 || pixels.size < w * h) null
            else Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        } catch (e: Exception) { null }
        cursorHX = hotX; cursorHY = hotY
        postInvalidate()
    }

    fun moverCursor(x: Int, y: Int) {
        cursorX = x; cursorY = y; cursorVisivel = true
        if (cursor != null) postInvalidate()
    }

    /** Durante a rolagem por toque o Windows esconde o ponteiro; aqui também. */
    fun esconderCursor() {
        if (!cursorVisivel) return
        cursorVisivel = false
        postInvalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        s.tamanhoMudou(w, h)
    }

    // ---- Toque: cada dedo vai como toque de verdade para o Windows ----

    // Um dedo = toque no Windows. Dois dedos = pinça/arrasto locais (o toque do 1º dedo é cancelado).
    private var gesto = false
    private var dedoNoWindows = -1
    // Toque rápido com dois dedos (sem pinça nem arrasto) = botão direito no ponto do 1º dedo.
    private var desceuEm = 0L
    private var desceuX = 0
    private var desceuY = 0
    private var meioX0 = 0f
    private var meioY0 = 0f
    private var dist0 = 0f
    private var gestoAndou = false
    private var gestoDedos = 0
    private val folgaGesto = 12 * resources.displayMetrics.density
    private var distAnt = 0f
    private var meioXAnt = 0f
    private var meioYAnt = 0f

    private fun distancia(e: MotionEvent): Float {
        val dx = e.getX(0) - e.getX(1); val dy = e.getY(0) - e.getY(1)
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        fun manda(tipo: Int, i: Int) =
            s.toque(tipo, e.getPointerId(i), paraWindowsX(e.getX(i)), paraWindowsY(e.getY(i)))
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gesto = false
                gestoAndou = false
                gestoDedos = 1
                desceuEm = e.eventTime
                desceuX = paraWindowsX(e.getX(0)); desceuY = paraWindowsY(e.getY(0))
                dedoNoWindows = e.getPointerId(0)
                manda(SessaoActivity.TOQUE_DESCE, 0)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (!gesto) {
                    gesto = true
                    if (dedoNoWindows >= 0) {
                        val i = e.findPointerIndex(dedoNoWindows)
                        if (i >= 0) manda(SessaoActivity.TOQUE_CANCELA, i)
                        dedoNoWindows = -1
                    }
                }
                gestoDedos = maxOf(gestoDedos, e.pointerCount)
                if (e.pointerCount >= 2) {
                    distAnt = distancia(e)
                    meioXAnt = (e.getX(0) + e.getX(1)) / 2; meioYAnt = (e.getY(0) + e.getY(1)) / 2
                    if (e.pointerCount == 2) { dist0 = distAnt; meioX0 = meioXAnt; meioY0 = meioYAnt }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (!gesto) {
                    if (dedoNoWindows >= 0) {
                        val i = e.findPointerIndex(dedoNoWindows)
                        if (i >= 0) manda(SessaoActivity.TOQUE_MOVE, i)
                    }
                } else if (e.pointerCount >= 2) {
                    val d = distancia(e)
                    val mx = (e.getX(0) + e.getX(1)) / 2; val my = (e.getY(0) + e.getY(1)) / 2
                    if (kotlin.math.abs(d - dist0) > folgaGesto || kotlin.math.abs(mx - meioX0) > folgaGesto ||
                        kotlin.math.abs(my - meioY0) > folgaGesto) gestoAndou = true
                    // Dedos ainda parados: pode ser o toque de dois dedos; a imagem não treme.
                    if (!gestoAndou) return true
                    val novoZoom = if (distAnt > 0) (zoom * d / distAnt).coerceIn(1f, 4f) else zoom
                    // Mantém parado o ponto entre os dedos e soma o arrasto.
                    desX = mx - (meioXAnt - desX) * (novoZoom / zoom)
                    desY = my - (meioYAnt - desY) * (novoZoom / zoom)
                    zoom = novoZoom
                    if (zoom < 1.03f) { zoom = 1f }
                    limitar()
                    distAnt = d; meioXAnt = mx; meioYAnt = my
                    invalidate()
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (gesto && e.pointerCount - 1 >= 2) {
                    // Sobram 2+ dedos: recomeça a medida sem pular.
                    val resto = (0 until e.pointerCount).filter { it != e.actionIndex }
                    val a = resto[0]; val b = resto[1]
                    val dx = e.getX(a) - e.getX(b); val dy = e.getY(a) - e.getY(b)
                    distAnt = kotlin.math.sqrt(dx * dx + dy * dy)
                    meioXAnt = (e.getX(a) + e.getX(b)) / 2; meioYAnt = (e.getY(a) + e.getY(b)) / 2
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!gesto && dedoNoWindows >= 0) manda(SessaoActivity.TOQUE_SOBE, 0)
                else if (gesto && !gestoAndou && gestoDedos == 2 && e.eventTime - desceuEm < 400) s.botaoDireito(desceuX, desceuY)
                dedoNoWindows = -1
                gesto = false
            }
            MotionEvent.ACTION_CANCEL -> {
                if (!gesto && dedoNoWindows >= 0) manda(SessaoActivity.TOQUE_CANCELA, 0)
                dedoNoWindows = -1
                gesto = false
            }
        }
        return true
    }

    // ---- Teclado do celular ----

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(out: EditorInfo): InputConnection {
        // Sem sugestões: cada letra vai na hora, como num teclado físico.
        out.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        out.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_ACTION_NONE
        return Conexao()
    }

    private inner class Conexao : BaseInputConnection(this, false) {
        // "Em composição" é só anotação local até terminar — nada vai pro Windows
        // nesse meio tempo. Corrigido em 10/11/2026: ao colar texto longo pela
        // bandeja de área de transferência do teclado, alguns teclados avisam o
        // texto em vários pedaços de "composição", às vezes fora de ordem — o
        // código antigo tentava reaproveitar cada pedaço (apagar só a diferença e
        // retiptar), e um pedaço fora de ordem corrompia o texto de verdade no
        // Windows remoto (ex.: um comando do PowerShell saiu embaralhado). Agora
        // cada aviso de composição só atualiza a anotação; o texto só é mandado de
        // verdade quando a composição termina (aqui ou em commitText), sempre com
        // o valor final e completo que o teclado garante — nunca um pedaço
        // intermediário.
        private var compondo = ""

        override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
            compondo = text.toString(); return true
        }

        override fun finishComposingText(): Boolean {
            if (compondo.isNotEmpty()) { s.digitar(compondo); compondo = "" }
            return true
        }

        override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
            val t = text.toString()
            android.util.Log.d("PocketDesk", "teclado: commit ${t.length} caracteres")
            s.digitar(t)
            compondo = ""
            return true
        }

        override fun deleteSurroundingText(antes: Int, depois: Int): Boolean {
            // Nada foi mandado pro Windows enquanto estava em composição: só esquece.
            if (compondo.isNotEmpty()) { compondo = ""; return true }
            repeat(antes) { s.tecla(SessaoActivity.VK_BACK) }
            repeat(depois) { s.tecla(SessaoActivity.VK_DELETE) }
            return true
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN) s.teclaAndroid(event)
            return true
        }

        override fun performEditorAction(actionCode: Int): Boolean {
            s.tecla(SessaoActivity.VK_RETURN); return true
        }
    }
}
