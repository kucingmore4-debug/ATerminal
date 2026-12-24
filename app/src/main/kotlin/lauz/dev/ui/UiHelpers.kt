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

/** Font bundel dari assets, dipilih lewat android:tag di layout. */
fun MainActivity.font(name: String): Typeface {
    var tf = fontCache[name]
    if (tf == null) {
        if ("serif" == name) {
            fontCache[name] = Typeface.SERIF
            return Typeface.SERIF
        }
        val file = when (name) {
            "sansm" -> "fonts/sans_medium.ttf"
            "mono" -> "fonts/mono_regular.ttf"
            else -> "fonts/sans_regular.ttf"
        }
        tf = try {
            Typeface.createFromAsset(assets, file)
        } catch (e: Exception) {
            Typeface.DEFAULT
        }
        fontCache[name] = tf
    }
    return tf
}

internal fun MainActivity.applyFonts(view: View) {
    if (view is TextView && view.tag is String) {
        view.typeface = font(view.tag as String)
    }
    if (view is ViewGroup) {
        for (i in 0 until view.childCount) {
            applyFonts(view.getChildAt(i))
        }
    }
}

/** Dialog konfirmasi custom AMOLED, bukan AlertDialog bawaan. */
internal fun MainActivity.showConfirmDialog(
    iconRes: Int, title: String, message: String,
    positiveText: String, danger: Boolean,
    action: Runnable
) {
    val dialog = Dialog(this, R.style.AppDialog)
    dialog.setContentView(R.layout.dialog_confirm)
    applyFonts(dialog.findViewById(android.R.id.content))
    val window = dialog.window
    if (window != null) {
        val maxWidth = resources.getDimensionPixelSize(R.dimen.nav_max_width)
        val width = minOf(
            (resources.displayMetrics.widthPixels * 0.88).toInt(), maxWidth
        )
        window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        window.setGravity(Gravity.CENTER)
    }
    dialog.findViewById<ImageView>(R.id.dialogIcon).setImageResource(iconRes)
    dialog.findViewById<TextView>(R.id.dialogTitle).text = title
    dialog.findViewById<TextView>(R.id.dialogMessage).text = message
    val positive = dialog.findViewById<Button>(R.id.dialogPositive)
    positive.text = positiveText
    if (danger) {
        positive.setTextColor(getColor(R.color.status_red))
    }
    val cancel = dialog.findViewById<View>(R.id.dialogCancel)
    Motion.pressFeedback(cancel)
    Motion.pressFeedback(positive)
    cancel.setOnClickListener { dialog.dismiss() }
    positive.setOnClickListener {
        dialog.dismiss()
        action.run()
    }
    dialog.show()
    val content = dialog.findViewById<View>(android.R.id.content)
    if (content != null && Motion.enabled(content)) {
        content.alpha = 0f
        content.scaleX = 0.96f
        content.scaleY = 0.96f
        content.animate().alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(160).setInterpolator(Motion.easing)
            .withStartAction(null).withEndAction(null).start()
    }
}

/** Snackbar custom AMOLED, pengganti Toast bawaan. */
fun MainActivity.showSnackbar(message: String) {
    uiHandler.removeCallbacksAndMessages("snackbar")
    snackbarText.text = message
    snackbarText.animate().cancel()
    val offset = 16 * resources.displayMetrics.density
    if (!Motion.enabled(snackbarText)) {
        Motion.reset(snackbarText)
        snackbarText.visibility = View.VISIBLE
        uiHandler.postDelayed({
            Motion.hide(snackbarText)
        }, "snackbar", 2600)
        return
    }
    snackbarText.visibility = View.VISIBLE
    snackbarText.alpha = 0f
    snackbarText.translationX = 0f
    snackbarText.translationY = offset
    snackbarText.scaleX = 1f
    snackbarText.scaleY = 1f
    snackbarText.animate().alpha(1f).translationY(0f)
        .setDuration(180).setInterpolator(Motion.easing)
        .withStartAction(null).withEndAction(null).start()
    uiHandler.postDelayed({
        snackbarText.animate().alpha(0f).translationY(offset)
            .setDuration(160).setInterpolator(Motion.easing)
            .withStartAction(null)
            .withEndAction { Motion.hide(snackbarText) }
            .start()
    }, "snackbar", 2600)
}

// ---------- Terminal ----------

/** Session terminal baru yang langsung menjalankan perintah (login agent). */
fun MainActivity.openTerminalWithCommand(name: String, command: String): Boolean {
    if (!RootfsInstaller.isInstalled(this)) {
        showSnackbar("Install Ubuntu first from the Terminal tab")
        return false
    }
    if (!startSession()) return false
    val entry = activeEntry()
    if (entry != null) {
        entry.name = name
        rebuildSessionList()
        uiHandler.postDelayed({
            if (entry.session.isRunning) {
                entry.session.write(command + "\n")
            }
        }, 900)
    }
    return true
}
