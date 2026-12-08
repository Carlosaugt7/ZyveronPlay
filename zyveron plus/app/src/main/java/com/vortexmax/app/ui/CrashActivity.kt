package com.vortexmax.app.ui

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatButton

/**
 * Tela de recuperação segura (processo :crash isolado) igual ao Zyveron Play.
 * Evita o fechamento silencioso "apresenta falhas continuamente" e exibe o motivo real
 * com opções para reiniciar ou limpar cache.
 */
class CrashActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val errMsg = intent.getStringExtra("CRASH_ERROR") ?: "Erro desconhecido"
        val trace = intent.getStringExtra("CRASH_STACKTRACE") ?: "Sem detalhes disponíveis."
        val d = resources.displayMetrics.density

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF070D19.toInt())
            setPadding((20 * d).toInt(), (24 * d).toInt(), (20 * d).toInt(), (20 * d).toInt())
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val title = TextView(this).apply {
            text = "⚠ Zyveron Plus encontrou uma falha inesperada"
            setTextColor(0xFFFCA5A5.toInt())
            textSize = 16.5f
            setTypeface(null, Typeface.BOLD)
        }

        val sub = TextView(this).apply {
            text = "Envie um print desta tela ao suporte se o problema persistir:"
            setTextColor(0xFF9CB0CC.toInt())
            textSize = 12f
            setPadding(0, (4 * d).toInt(), 0, (12 * d).toInt())
        }

        val summaryBox = TextView(this).apply {
            text = errMsg
            setTextColor(Color.WHITE)
            setBackgroundColor(0xFF101B2E.toInt())
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
        }

        val traceScroll = ScrollView(this).apply {
            setBackgroundColor(0xFF03060C.toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply {
                topMargin = (10 * d).toInt()
                bottomMargin = (14 * d).toInt()
            }
        }

        val traceText = TextView(this).apply {
            text = trace
            setTextColor(0xFF94A3B8.toInt())
            typeface = Typeface.MONOSPACE
            textSize = 10f
            setPadding((10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt())
        }
        traceScroll.addView(traceText)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val btnRestart = AppCompatButton(this).apply {
            text = "🔄 Reiniciar App"
            isAllCaps = false
            setTextColor(Color.BLACK)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, (44 * d).toInt(), 1f).apply {
                marginEnd = (8 * d).toInt()
            }
            TvUiHelpers.applyActionButtonFocus(this, "#22C55E", "#4ADE80", "#86EFAC")
            setOnClickListener { restartApp() }
        }

        val btnClear = AppCompatButton(this).apply {
            text = "🧹 Limpar Cache"
            isAllCaps = false
            setTextColor(Color.WHITE)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, (44 * d).toInt(), 1f)
            TvUiHelpers.applyActionButtonFocus(this, "#1E293B", "#EF4444", "#FCA5A5")
            setOnClickListener {
                runCatching { cacheDir.deleteRecursively() }
                restartApp()
            }
        }

        btnRow.addView(btnRestart)
        btnRow.addView(btnClear)

        root.addView(title)
        root.addView(sub)
        root.addView(summaryBox)
        root.addView(traceScroll)
        root.addView(btnRow)
        setContentView(root)
        btnRestart.requestFocus()
    }

    private fun restartApp() {
        val intent = Intent(this, SplashActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        startActivity(intent)
        finish()
    }
}
