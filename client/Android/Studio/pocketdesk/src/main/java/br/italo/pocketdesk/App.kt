package br.italo.pocketdesk

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.freerdp.freerdpcore.application.GlobalApp

/** A aplicação precisa ser a GlobalApp do FreeRDP (ela guarda as sessões abertas). */
class App : GlobalApp()

/** Cores e peças de tela comuns (as mesmas dos outros apps do autor). */
object Ui {
    val FUNDO = Color.parseColor("#0F1115")
    val CARTAO = Color.parseColor("#1B1F27")
    val LARANJA = Color.parseColor("#EC7000")
    val AZUL = Color.parseColor("#003399")
    val TEXTO = Color.WHITE
    val TEXTO_FRACO = Color.parseColor("#9AA3B2")

    fun dp(ctx: Context, v: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics
    ).toInt()

    fun fundoArredondado(cor: Int, raio: Float) = GradientDrawable().apply {
        setColor(cor); cornerRadius = raio
    }

    fun texto(ctx: Context, s: String, tamanho: Float, cor: Int = TEXTO, negrito: Boolean = false) =
        TextView(ctx).apply {
            text = s
            setTextColor(cor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, tamanho)
            if (negrito) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    fun botao(ctx: Context, s: String, cor: Int = LARANJA, acao: () -> Unit) =
        texto(ctx, s, 17f, negrito = true).apply {
            gravity = Gravity.CENTER
            val p = dp(ctx, 14)
            setPadding(p, p, p, p)
            background = fundoArredondado(cor, dp(ctx, 14).toFloat())
            setOnClickListener { acao() }
        }

    fun campo(ctx: Context, dica: String, valor: String, senha: Boolean = false) = EditText(ctx).apply {
        hint = dica
        setText(valor)
        setSingleLine()
        inputType = if (senha) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }

    fun coluna(ctx: Context, vararg filhos: View) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        val p = dp(ctx, 20)
        setPadding(p, dp(ctx, 8), p, 0)
        filhos.forEach { addView(it) }
    }

    fun dialogo(a: Activity) = AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
}
