package lauz.dev.ui

import android.view.View
import android.view.animation.DecelerateInterpolator
import lauz.dev.data.rootfs.RootfsInstaller

// ---------- agents ----------

// showAgentsScreen(chat) dan onActivityResult(...) dari range Java
// 2343-2439 tidak diduplikat di sini: keduanya sudah jadi member
// MainActivity core (showAgentsScreen dipanggil AgentsController dari
// package lain, onActivityResult memang harus override member).

// ---------- overlay ----------

/**
 * Tampilkan overlay dengan fade+scale murah. Hanya animasi saat
 * overlay sebelumnya sembunyi; update progress yang memanggil
 * beruntun tidak mengulang animasi. ViewPropertyAnimator mengikuti
 * animator duration scale sistem (0 = langsung tampil penuh).
 */
internal fun MainActivity.showOverlayAnimated() {
    overlayAnimToken++
    overlay.animate().cancel()
    if (overlay.visibility != View.VISIBLE) {
        overlay.alpha = 0f
        overlay.scaleX = 0.98f
        overlay.scaleY = 0.98f
        overlay.visibility = View.VISIBLE
        overlay.animate().alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(180)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction(null)
            .start()
    } else {
        overlay.alpha = 1f
        overlay.scaleX = 1f
        overlay.scaleY = 1f
    }
}

internal fun MainActivity.showOverlay(
    title: String, message: String, percent: Int,
    buttonText: String?, listener: View.OnClickListener?
) {
    showOverlayAnimated()
    overlayTitle.text = title
    overlayText.text = message
    overlayPercent.visibility = View.GONE
    overlaySteps.visibility = View.GONE
    overlaySize.text = ""
    overlaySpeed.text = ""
    overlayCurrent.visibility = View.GONE
    overlayButton2.visibility = View.GONE
    overlayButton.isEnabled = true
    if (percent >= 0) {
        overlayProgress.isIndeterminate = false
        overlayProgress.max = 1000
        overlayProgress.setProgress(percent * 10, true)
    } else {
        overlayProgress.isIndeterminate = true
    }
    if (buttonText != null) {
        overlayProgress.visibility = View.GONE
        overlayButton.text = buttonText
        overlayButton.setOnClickListener(listener)
        overlayButton.visibility = View.VISIBLE
    } else {
        overlayProgress.visibility = View.VISIBLE
        overlayButton.visibility = View.GONE
    }
}

internal fun MainActivity.hideOverlay() {
    if (!overlayReady() || overlay.visibility != View.VISIBLE) {
        return
    }
    // Token: fade-out ini tidak boleh menyembunyikan overlay yang
    // ditampilkan lagi (showOverlay/showInstallOverlay) sebelum
    // animasinya selesai.
    val token = ++overlayAnimToken
    overlay.animate().cancel()
    overlay.animate().alpha(0f).scaleX(0.98f).scaleY(0.98f)
        .setDuration(130)
        .setInterpolator(DecelerateInterpolator())
        .withEndAction {
            if (token == overlayAnimToken) {
                overlay.visibility = View.GONE
                overlay.alpha = 1f
                overlay.scaleX = 1f
                overlay.scaleY = 1f
            }
        }
        .start()
}
