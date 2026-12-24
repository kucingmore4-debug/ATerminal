package lauz.dev.ui

import android.graphics.Color
import android.view.View
import android.widget.Button
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import com.termux.terminal.TerminalEmulator
import lauz.dev.R
import lauz.dev.data.rootfs.*
import lauz.dev.data.toolchain.Toolchain
import lauz.dev.service.AgentService
import lauz.dev.service.TerminalService
import lauz.dev.ui.agents.AgentsController
import lauz.dev.ui.common.BottomSheet
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal fun MainActivity.setupSettings() {
    val density = resources.displayMetrics.density
    val fontValue = findViewById<TextView>(R.id.settingsFontValue)
    val fontSeek = findViewById<SeekBar>(R.id.settingsFontSeek)
    val fontDp = (fontSizePx / density).roundToInt()
    fontSeek.progress = max(0, min(24, fontDp - 8))
    fontValue.text = fontDp.toString()
    fontSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(
            seekBar: SeekBar, progress: Int, fromUser: Boolean
        ) {
            val dp = progress + 8
            fontValue.setTextIfChanged(dp.toString())
            val newSize = (dp * density).roundToInt()
            if (newSize != fontSizePx) {
                fontSizePx = newSize
                terminalView.setTextSize(fontSizePx)
            }
            // Drag memicu onProgressChanged beruntun: tulis prefs
            // sekali setelah berhenti (token sama dengan pinch
            // onScale), bukan editor baru tiap langkah.
            uiHandler.removeCallbacksAndMessages("fontSize")
            uiHandler.postDelayed({
                prefs.edit().putInt("fontSizePx", fontSizePx).apply()
            }, "fontSize", 300)
        }

        override fun onStartTrackingTouch(seekBar: SeekBar) {}
        override fun onStopTrackingTouch(seekBar: SeekBar) {
            uiHandler.removeCallbacksAndMessages("fontSize")
            prefs.edit().putInt("fontSizePx", fontSizePx).apply()
        }
    })
    val cursorButtons = arrayOf(
        findViewById<Button>(R.id.settingsCursorBlock),
        findViewById<Button>(R.id.settingsCursorUnderline),
        findViewById<Button>(R.id.settingsCursorBar)
    )
    for (i in cursorButtons.indices) {
        val style = i
        cursorButtons[i].setOnClickListener {
            prefs.edit().putInt("cursorStyle", style).apply()
            updateCursorButtons(cursorButtons)
            for (e in sessions) {
                e.session.emulator?.setCursorStyle()
            }
            terminalView.onScreenUpdated()
        }
    }
    updateCursorButtons(cursorButtons)
    val extraKeys = findViewById<Switch>(R.id.settingsExtraKeys)
    extraKeys.isChecked = prefs.getBoolean("extraKeys", true)
    extraKeys.setOnCheckedChangeListener { _, checked ->
        prefs.edit().putBoolean("extraKeys", checked).apply()
        extraKeysBox.visibility = if (checked) View.VISIBLE else View.GONE
    }
    val keepScreenOn = findViewById<Switch>(R.id.settingsKeepScreenOn)
    keepScreenOn.isChecked = prefs.getBoolean("keepScreenOn", false)
    keepScreenOn.setOnCheckedChangeListener { _, checked ->
        prefs.edit().putBoolean("keepScreenOn", checked).apply()
        applyKeepScreenOn()
    }
    val foreground = findViewById<Switch>(R.id.settingsForeground)
    foreground.isChecked = prefs.getBoolean("foregroundService", true)
    foreground.setOnCheckedChangeListener { _, checked ->
        prefs.edit().putBoolean("foregroundService", checked).apply()
        if (!checked) {
            TerminalService.stop(this)
            AgentService.stop(this)
        } else if (runningCount() > 0) {
            requestNotificationPermission()
            TerminalService.start(this)
        }
    }
    val bell = findViewById<Switch>(R.id.settingsBell)
    bell.isChecked = prefs.getBoolean("bellVibrate", false)
    bell.setOnCheckedChangeListener { _, checked ->
        prefs.edit().putBoolean("bellVibrate", checked).apply()
    }
}

internal fun MainActivity.updateCursorButtons(buttons: Array<Button>) {
    val selected = prefs.getInt(
        "cursorStyle", TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR
    )
    for (i in buttons.indices) {
        buttons[i].setBackgroundResource(
            if (i == selected) R.drawable.bg_segment_selected
            else R.drawable.bg_segment
        )
        buttons[i].setTextColor(
            if (i == selected) Color.WHITE else getColor(R.color.text_muted)
        )
    }
}
