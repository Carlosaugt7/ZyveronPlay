package com.vortexmax.app.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View

object TvUiHelpers {
    private val handler = Handler(Looper.getMainLooper())

    /**
     * Aplica fundo e borda super nítida quando o controle remoto (ou toque) foca o botão.
     */
    fun applyActionButtonFocus(
        view: View,
        normalColorHex: String = "#16294B",
        focusedColorHex: String = "#0EA5E9",
        strokeColorHex: String = "#38BDF8",
        radiusDp: Float = 10f
    ) {
        val d = view.resources.displayMetrics.density
        val r = radiusDp * d
        val normal = GradientDrawable().apply {
            cornerRadius = r
            setColor(Color.parseColor(normalColorHex))
            setStroke((1.5f * d).toInt(), Color.parseColor(strokeColorHex))
        }
        val focused = GradientDrawable().apply {
            cornerRadius = r
            setColor(Color.parseColor(focusedColorHex))
            setStroke((3f * d).toInt(), Color.WHITE)
        }
        view.backgroundTintList = null
        view.background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(android.R.attr.state_selected), focused)
            addState(intArrayOf(), normal)
        }
        view.setOnFocusChangeListener { v, hasFocus ->
            val s = if (hasFocus) 1.06f else 1.0f
            v.animate().scaleX(s).scaleY(s).setDuration(110).start()
        }
    }

    /**
     * Dispara onLongOk ao segurar o botão OK/Enter por ~1.7s no controle remoto (ou toque longo no smartphone).
     */
    fun attachLongPressOk(view: View, holdMillis: Long = 1700L, onLongOk: () -> Unit) {
        var fired = false
        val trigger = Runnable {
            fired = true
            onLongOk()
        }

        view.setOnLongClickListener {
            handler.removeCallbacks(trigger)
            onLongOk()
            true
        }

        view.setOnKeyListener { _, keyCode, event ->
            val isOk = keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                keyCode == KeyEvent.KEYCODE_ENTER ||
                keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
            if (!isOk) return@setOnKeyListener false

            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (event.repeatCount == 0) {
                        fired = false
                        handler.removeCallbacks(trigger)
                        handler.postDelayed(trigger, holdMillis)
                    }
                    false
                }
                KeyEvent.ACTION_UP -> {
                    handler.removeCallbacks(trigger)
                    // Consome o UP se já disparou o long press para não abrir o item ao soltar o botão
                    fired
                }
                else -> false
            }
        }
    }
}
