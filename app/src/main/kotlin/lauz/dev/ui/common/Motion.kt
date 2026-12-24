package lauz.dev.ui.common

import android.animation.ValueAnimator
import android.os.Build
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * Animasi murah bersama: hanya alpha/translation/scale lewat
 * ViewPropertyAnimator, tanpa animasi layout params per frame.
 * Semua helper menghormati animator duration scale sistem:
 * bila animasi dimatikan (scale 0), state akhir dipasang
 * langsung tanpa animasi. Animator lama selalu di-cancel dan
 * alpha/translation/scale di-reset saat view disembunyikan,
 * supaya tidak ada sisa state yang bikin glitch saat view
 * ditampilkan lagi.
 */
internal object Motion {

    val easing = DecelerateInterpolator(1.6f)

    fun enabled(view: View): Boolean {
        if (Build.VERSION.SDK_INT >= 26) {
            return ValueAnimator.areAnimatorsEnabled()
        }
        return try {
            Settings.Global.getFloat(
                view.context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE, 1f
            ) > 0f
        } catch (e: Exception) {
            true
        }
    }

    fun reset(view: View) {
        view.animate().cancel()
        view.alpha = 1f
        view.translationX = 0f
        view.translationY = 0f
        view.scaleX = 1f
        view.scaleY = 1f
    }

    fun hide(view: View) {
        reset(view)
        view.visibility = View.GONE
    }

    /** Masuk layar: fade + geser kecil dari arah pindah tab. */
    fun enter(view: View, fromXPx: Float, durationMs: Long = 180) {
        view.animate().cancel()
        view.visibility = View.VISIBLE
        view.translationY = 0f
        view.scaleX = 1f
        view.scaleY = 1f
        if (!enabled(view)) {
            view.alpha = 1f
            view.translationX = 0f
            return
        }
        view.alpha = 0f
        view.translationX = fromXPx
        view.animate().alpha(1f).translationX(0f)
            .setDuration(durationMs).setInterpolator(easing)
            .withStartAction(null).withEndAction(null).start()
    }

    /** Pop kecil saat elemen jadi terpilih, mis. pill nav. */
    fun pop(view: View, fromScale: Float = 0.93f) {
        view.animate().cancel()
        view.alpha = 1f
        view.translationX = 0f
        view.translationY = 0f
        if (!enabled(view)) {
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }
        view.scaleX = fromScale
        view.scaleY = fromScale
        view.animate().scaleX(1f).scaleY(1f)
            .setDuration(160).setInterpolator(easing)
            .withStartAction(null).withEndAction(null).start()
    }

    fun press(view: View, pressed: Boolean, scale: Float = 0.96f) {
        view.animate().cancel()
        if (!enabled(view)) {
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }
        val target = if (pressed) scale else 1f
        view.animate().scaleX(target).scaleY(target)
            .setDuration(if (pressed) 90 else 130)
            .setInterpolator(easing)
            .withStartAction(null).withEndAction(null).start()
    }

    /**
     * Press feedback scale untuk tombol dari layout. Listener
     * mengembalikan false, jadi click/ripple bawaan view tetap
     * jalan seperti biasa dan listener ini tidak menggantikan
     * OnClickListener milik caller.
     */
    fun pressFeedback(view: View?, scale: Float = 0.96f) {
        if (view == null) return
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    if (v.isEnabled) press(v, true, scale)
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL,
                MotionEvent.ACTION_OUTSIDE -> press(v, false, scale)
            }
            false
        }
    }
}
