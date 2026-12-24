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
import lauz.dev.ui.agents.onComposerKeyboardChanged
import lauz.dev.ui.agents.stopForDistroChange
import lauz.dev.ui.common.Motion

/**
 * Keyboard terbuka di Terminal/Agents -> bottom nav sembunyi dan
 * konten memakai ruang penuh sampai extra keys/composer nempel
 * di atas keyboard. Keyboard tutup -> nav muncul lagi.
 */
internal fun MainActivity.setupKeyboardWatcher() {
    val root = findViewById<View>(android.R.id.content)
    val rect = android.graphics.Rect()
    var lastBottom = -1
    var lastHeight = -1
    root.viewTreeObserver.addOnGlobalLayoutListener {
        val screenHeight = root.rootView.height
        if (screenHeight <= 0) return@addOnGlobalLayoutListener
        root.getWindowVisibleDisplayFrame(rect)
        if (rect.bottom == lastBottom && screenHeight == lastHeight) {
            return@addOnGlobalLayoutListener
        }
        lastBottom = rect.bottom
        lastHeight = screenHeight
        val keyboardHeight = screenHeight - rect.bottom
        val open = keyboardHeight > screenHeight * 0.15
        if (open != keyboardOpen) {
            keyboardOpen = open
            updateBottomNavVisibility()
            agentsController?.onComposerKeyboardChanged(open)
        }
    }
}

internal fun MainActivity.updateBottomNavVisibility() {
    // IME berubah: JANGAN animasikan margin konten / bottom nav.
    // adjustResize sudah menganimasikan resize jendela; animasi
    // margin 240ms di atasnya me-relayout seluruh konten tiap
    // frame, mengganggu input connection EditText composer
    // (ketikan tidak masuk) dan menimbulkan ghosting teks dobel
    // saat keyboard naik/turun. Pasang state akhir seketika.
    val hide = keyboardOpen && (currentScreen == SCREEN_TERMINAL
        || currentScreen == SCREEN_AGENTS)
    navMarginAnimator?.cancel()
    navMarginAnimator = null
    bottomNav.animate().cancel()
    Motion.reset(bottomNav)
    bottomNav.visibility = if (hide) View.GONE else View.VISIBLE
    val params = contentFrame.layoutParams as FrameLayout.LayoutParams
    val target = if (hide) 0
        else resources.getDimensionPixelSize(R.dimen.content_bottom_margin)
    if (params.bottomMargin != target) {
        params.bottomMargin = target
        contentFrame.layoutParams = params
    }
    if (keyboardOpen) {
        // Batalkan animasi masuk layar yang mungkin masih jalan
        // supaya tidak ada alpha/translation tertinggal di atas
        // resize IME.
        for (screen in arrayOf(screenHome, screenTerminal,
            screenAgents, screenAgentChat, screenSettings)) {
            if (screen.visibility == View.VISIBLE) {
                screen.animate().cancel()
                screen.alpha = 1f
                screen.translationX = 0f
                screen.translationY = 0f
            }
        }
    }
}

internal fun MainActivity.hideKeyboard() {
    val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    imm?.hideSoftInputFromWindow(terminalView.windowToken, 0)
    terminalView.clearFocus()
}
