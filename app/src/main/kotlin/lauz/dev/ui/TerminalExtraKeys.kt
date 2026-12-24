package lauz.dev.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.terminal.TextStyle
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import java.lang.ref.WeakReference
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import lauz.dev.R
import lauz.dev.data.rootfs.RootfsInstaller
import lauz.dev.service.TerminalService
import lauz.dev.ui.agents.AgentsController
import lauz.dev.ui.agents.onAttachmentPicked
import lauz.dev.ui.agents.stopForDistroChange
import lauz.dev.ui.common.Motion

internal fun MainActivity.setupTerminal() {
    val density = resources.displayMetrics.density
    fontSizePx = prefs.getInt("fontSizePx", (14 * density).toInt())

    terminalView.setTerminalViewClient(this)
    // setTextSize dulu: setTypeface membaca renderer yang baru
    // dibuat oleh setTextSize, urutan terbalik bikin NPE.
    terminalView.setTextSize(fontSizePx)
    terminalView.setTypeface(font("mono"))

    buildExtraKeys()
    extraKeysBox.visibility =
        if (prefs.getBoolean("extraKeys", true)) View.VISIBLE else View.GONE

    setupDrawer()
}

/**
 * Extra keys 2 baris yang selalu pas lebar layar: tiap tombol
 * weight sama, jadi menyesuaikan layar kecil/besar tanpa scroll.
 */
internal fun MainActivity.buildExtraKeys() {
    val row = findViewById<LinearLayout>(R.id.extraKeysRow)
    val row2 = findViewById<LinearLayout>(R.id.extraKeysRow2)
    if (row.childCount > 0 || row2.childCount > 0) return
    addKey(row, "☰", "DRAWER")
    addKey(row, "ESC", "\u001b")
    addKey(row, "TAB", "\t")
    ctrlButton = addToggle(row, "CTRL", true)
    altButton = addToggle(row, "ALT", false)
    addKey(row, "-", "-")
    addKey(row, "|", "|")
    addKey(row, "/", "/")
    addKey(row, "~", "~")
    addKey(row, "⌨", null)
    addKey(row2, "HOME", "\u001b[H")
    addRepeatKey(row2, "←", "\u001b[D")
    addRepeatKey(row2, "↑", "\u001b[A")
    addRepeatKey(row2, "↓", "\u001b[B")
    addRepeatKey(row2, "→", "\u001b[C")
    addKey(row2, "END", "\u001b[F")
    addRepeatKey(row2, "PGUP", "\u001b[5~")
    addRepeatKey(row2, "PGDN", "\u001b[6~")
    addRepeatKey(row2, "DEL", "\u001b[3~")
    addRepeatKey(row2, "⌫", "\u007f")
    trimLastKeyMargin(row)
    trimLastKeyMargin(row2)
}

internal fun MainActivity.trimLastKeyMargin(row: LinearLayout) {
    if (row.childCount == 0) return
    val last = row.getChildAt(row.childCount - 1)
    val params = last.layoutParams as LinearLayout.LayoutParams
    params.marginEnd = 0
    last.layoutParams = params
}

internal fun MainActivity.baseKeyButton(label: String): Button {
    val button = Button(this)
    button.text = label
    button.setTextColor(getColor(R.color.text_primary))
    button.textSize = 10f
    button.typeface = font("mono")
    button.isAllCaps = false
    button.setBackgroundResource(R.drawable.bg_key)
    button.isFocusable = false
    button.minWidth = 0
    button.minimumWidth = 0
    button.minHeight = 0
    button.minimumHeight = 0
    button.setPadding(0, 0, 0, 0)
    val density = resources.displayMetrics.density
    // Weight sama untuk semua tombol: baris selalu pas lebar layar.
    val params = LinearLayout.LayoutParams(
        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f
    )
    params.marginEnd = (2 * density).toInt()
    button.layoutParams = params
    Motion.pressFeedback(button, 0.95f)
    return button
}

internal fun MainActivity.addKey(row: LinearLayout, label: String, sequence: String?) {
    val button = baseKeyButton(label)
    button.setOnClickListener {
        if ("DRAWER" == sequence) {
            openDrawer()
            return@setOnClickListener
        }
        if (sequence == null) {
            if (!terminalView.hasFocus()) terminalView.requestFocus()
            val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                as? InputMethodManager
            imm?.toggleSoftInput(0, 0)
            return@setOnClickListener
        }
        sendExtraKey(sequence)
    }
    row.addView(button)
}

internal fun MainActivity.sendExtraKey(sequence: String) {
    activeSession()?.write(sequence)
    if (!terminalView.hasFocus()) terminalView.requestFocus()
}

/**
 * Tombol yang mengulang selama ditahan, seperti keyboard fisik:
 * kirim sekali saat ditekan, tunggu 400ms, lalu ulang tiap 50ms
 * sampai jari diangkat/digeser keluar tombol.
 */
internal fun MainActivity.addRepeatKey(row: LinearLayout, label: String, sequence: String) {
    val button = baseKeyButton(label)
    var repeating = false
    var activePointer = -1
    val repeat = object : Runnable {
        override fun run() {
            if (!repeating) return
            if (!button.isShown) {
                repeating = false
                activePointer = -1
                button.isPressed = false
                Motion.reset(button)
                return
            }
            sendExtraKey(sequence)
            uiHandler.postDelayed(this, 50)
        }
    }
    fun stopRepeat() {
        val wasRepeating = repeating
        repeating = false
        activePointer = -1
        button.isPressed = false
        uiHandler.removeCallbacks(repeat)
        if (wasRepeating) Motion.press(button, false, 0.95f)
    }
    button.setOnClickListener { sendExtraKey(sequence) }
    button.addOnAttachStateChangeListener(
        object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                stopRepeat()
            }
        }
    )
    button.setOnTouchListener { v, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!repeating) {
                    repeating = true
                    activePointer = event.getPointerId(0)
                    button.isPressed = true
                    Motion.press(button, true, 0.95f)
                    sendExtraKey(sequence)
                    uiHandler.removeCallbacks(repeat)
                    uiHandler.postDelayed(repeat, 400)
                }
                true
            }
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(activePointer)
                if (index >= 0) {
                    val x = event.getX(index)
                    val y = event.getY(index)
                    if (x < 0 || y < 0 || x > v.width || y > v.height) {
                        stopRepeat()
                    }
                }
                true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) ==
                    activePointer
                ) {
                    stopRepeat()
                }
                true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                stopRepeat()
                true
            }
            else -> true
        }
    }
    row.addView(button)
}

internal fun MainActivity.addToggle(row: LinearLayout, label: String, isCtrl: Boolean): Button {
    val button = baseKeyButton(label)
    button.setOnClickListener {
        if (isCtrl) {
            ctrlDown = !ctrlDown
        } else {
            altDown = !altDown
        }
        updateToggleColors()
        Motion.pop(button, 0.92f)
        if (!terminalView.hasFocus()) terminalView.requestFocus()
    }
    row.addView(button)
    return button
}

internal fun MainActivity.updateToggleColors() {
    ctrlButton?.let {
        it.setBackgroundResource(
            if (ctrlDown) R.drawable.bg_key_active else R.drawable.bg_key
        )
        it.setTextColor(
            if (ctrlDown) Color.WHITE else getColor(R.color.text_primary)
        )
    }
    altButton?.let {
        it.setBackgroundResource(
            if (altDown) R.drawable.bg_key_active else R.drawable.bg_key
        )
        it.setTextColor(
            if (altDown) Color.WHITE else getColor(R.color.text_primary)
        )
    }
}
