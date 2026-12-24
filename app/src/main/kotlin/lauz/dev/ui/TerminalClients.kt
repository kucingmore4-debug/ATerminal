package lauz.dev.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.terminal.TextStyle
import com.termux.view.TerminalViewClient
import lauz.dev.service.TerminalService

/**
 * Satu client untuk session sekaligus view, seperti MainActivity Java
 * yang implements kedua interface. Di Kotlin client-nya anonymous
 * object terpisah (extension tidak bisa meng-override interface),
 * disimpan core sebagai field `terminalClient` dan dipakai untuk
 * ProotLauncher.createSession, updateTerminalSessionClient, dan
 * terminalView.setTerminalViewClient.
 */
internal interface TerminalClients :
    TerminalSessionClient, TerminalViewClient

internal fun MainActivity.createTerminalClient(): TerminalClients {
    val activity = this
    return object : TerminalClients {

        // ---------- TerminalSessionClient ----------

        override fun onTextChanged(changedSession: TerminalSession) {
            if (changedSession == activity.activeSession()) {
                activity.terminalView.onScreenUpdated()
            }
        }

        override fun onTitleChanged(changedSession: TerminalSession) {
            // Nama session dikelola user lewat drawer, judul shell tidak
            // menimpanya. Update subtitle di tempat, jangan rebuild
            // seluruh daftar tiap perubahan judul.
            activity.updateSessionTitles()
        }

        override fun onSessionFinished(finishedSession: TerminalSession) {
            val suppressed = suppressFinish.remove(finishedSession)
            var index = -1
            for (i in sessions.indices) {
                if (sessions[i].session == finishedSession) index = i
            }
            if (index >= 0) {
                sessions.removeAt(index)
                if (activeIndex > index) activeIndex--
                if (activeIndex >= sessions.size) {
                    activeIndex = sessions.size - 1
                }
            }
            if (sessions.isEmpty()) {
                TerminalService.stop(activity)
            }
            val active = activity.activeSession()
            if (active != null) {
                activity.terminalView.attachSession(active)
            }
            activity.rebuildSessionList()
            activity.refreshStatus()
            if (suppressed) return
            // Exit bersih tanpa overlay/snackbar yang mengganggu:
            // masih ada session lain -> langsung pindah ke session itu
            // (mis. exit di Session 2, pindah ke Session 1);
            // session terakhir -> keyboard disembunyikan, balik Home.
            activity.hideOverlay()
            if (sessions.isEmpty()) {
                activity.hideKeyboard()
                if (activity.currentScreen == SCREEN_TERMINAL) {
                    activity.showScreen(SCREEN_HOME)
                }
            } else {
                activity.hideKeyboard()
                if (activity.currentScreen == SCREEN_TERMINAL) {
                    activity.terminalView.onScreenUpdated()
                }
            }
        }

        override fun onCopyTextToClipboard(
            session: TerminalSession, text: String?
        ) {
            val clipboard = activity.getSystemService(
                Context.CLIPBOARD_SERVICE
            ) as? ClipboardManager
            if (clipboard != null) {
                clipboard.setPrimaryClip(
                    ClipData.newPlainText("terminal", text)
                )
                activity.showSnackbar("Copied to clipboard")
            }
        }

        override fun onPasteTextFromClipboard(session: TerminalSession?) {
            val clipboard = activity.getSystemService(
                Context.CLIPBOARD_SERVICE
            ) as? ClipboardManager
            if (clipboard != null && clipboard.hasPrimaryClip()) {
                val clip = clipboard.primaryClip
                if (clip != null && clip.itemCount > 0) {
                    val text: CharSequence? =
                        clip.getItemAt(0).coerceToText(activity)
                    val active = activity.activeSession()
                    if (text != null && active != null) {
                        active.write(text.toString())
                    }
                }
            }
        }

        override fun onBell(session: TerminalSession) {
            if (!activity.prefs.getBoolean("bellVibrate", false)) return
            val vibrator = activity.getSystemService(
                Context.VIBRATOR_SERVICE
            ) as? Vibrator ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(
                    VibrationEffect.createOneShot(
                        50, VibrationEffect.DEFAULT_AMPLITUDE
                    )
                )
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(50)
            }
        }

        override fun onColorsChanged(session: TerminalSession) {
            activity.terminalView.onScreenUpdated()
        }

        override fun onTerminalCursorStateChange(state: Boolean) {
            // Cursor bar tipis dan tidak kedip, persis seperti Java.
            activity.terminalView.setTerminalCursorBlinkerState(false, true)
        }

        override fun setTerminalShellPid(session: TerminalSession, pid: Int) {
            Log.i(TAG, "proot pid=$pid")
        }

        override fun getTerminalCursorStyle(): Int =
            activity.prefs.getInt(
                "cursorStyle",
                TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR
            )

        // ---------- TerminalViewClient ----------

        override fun onScale(scale: Float): Float {
            val density = activity.resources.displayMetrics.density
            val min = (8 * density).toInt()
            val max = (32 * density).toInt()
            val newSize = Math.round(activity.fontSizePx * scale)
                .coerceIn(min, max)
            if (newSize != activity.fontSizePx) {
                activity.fontSizePx = newSize
                activity.terminalView.setTextSize(activity.fontSizePx)
                activity.prefs.edit()
                    .putInt("fontSizePx", activity.fontSizePx).apply()
            }
            return 1.0f
        }

        override fun onSingleTapUp(e: MotionEvent) {
            activity.terminalView.requestFocus()
            val imm = activity.getSystemService(
                Context.INPUT_METHOD_SERVICE
            ) as? InputMethodManager
            imm?.showSoftInput(activity.terminalView, 0)
        }

        override fun shouldBackButtonBeMappedToEscape(): Boolean = false

        override fun shouldEnforceCharBasedInput(): Boolean = true

        override fun shouldUseCtrlSpaceWorkaround(): Boolean = false

        override fun isTerminalViewSelected(): Boolean = true

        override fun copyModeChanged(copyMode: Boolean) {
        }

        override fun onKeyDown(
            keyCode: Int, e: KeyEvent, session: TerminalSession
        ): Boolean = false

        override fun onKeyUp(keyCode: Int, e: KeyEvent): Boolean = false

        override fun onLongPress(event: MotionEvent): Boolean = false

        override fun readControlKey(): Boolean = activity.ctrlDown

        override fun readAltKey(): Boolean = activity.altDown

        override fun readShiftKey(): Boolean = false

        override fun readFnKey(): Boolean = false

        override fun onCodePoint(
            codePoint: Int, ctrlDownFromEvent: Boolean,
            session: TerminalSession
        ): Boolean {
            if (activity.ctrlDown || activity.altDown) {
                activity.ctrlDown = false
                activity.altDown = false
                activity.updateToggleColors()
            }
            return false
        }

        override fun onEmulatorSet() {
            val emulator = activity.activeSession()?.emulator
            if (emulator != null) {
                val colors = emulator.mColors.mCurrentColors
                colors[TextStyle.COLOR_INDEX_FOREGROUND] =
                    0xFFF2F4FA.toInt()
                colors[TextStyle.COLOR_INDEX_BACKGROUND] =
                    0xFF000000.toInt()
                colors[TextStyle.COLOR_INDEX_CURSOR] =
                    0xFF38E1C6.toInt()
                colors[1] = 0xFFF87171.toInt()
                colors[2] = 0xFF4ADE80.toInt()
                colors[3] = 0xFFFBBF24.toInt()
                colors[4] = 0xFF7C6CFF.toInt()
                colors[7] = 0xFFF2F4FA.toInt()
                colors[15] = 0xFFFFFFFF.toInt()
            }
            activity.terminalView.setTerminalCursorBlinkerRate(0)
            activity.terminalView.setTerminalCursorBlinkerState(false, true)
        }

        // ---------- logging callbacks ----------

        override fun logError(tag: String?, message: String?) {
            Log.e(tag ?: "ATerminal", message ?: "")
        }

        override fun logWarn(tag: String?, message: String?) {
            Log.w(tag ?: "ATerminal", message ?: "")
        }

        override fun logInfo(tag: String?, message: String?) {
            Log.i(tag ?: "ATerminal", message ?: "")
        }

        override fun logDebug(tag: String?, message: String?) {
            Log.d(tag ?: "ATerminal", message ?: "")
        }

        override fun logVerbose(tag: String?, message: String?) {
            Log.v(tag ?: "ATerminal", message ?: "")
        }

        override fun logStackTraceWithMessage(
            tag: String?, message: String?, e: Exception?
        ) {
            Log.e(tag ?: "ATerminal", message ?: "", e)
        }

        override fun logStackTrace(tag: String?, e: Exception?) {
            Log.e(tag, "stack", e)
        }

        override fun hasLogLevelDebug(): Boolean = false

        override fun hasLogLevelVerbose(): Boolean = false
    }
}
