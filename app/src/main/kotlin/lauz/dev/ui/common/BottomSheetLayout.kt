package lauz.dev.ui.common

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewParent
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal fun BottomSheet.scheduleRefit() {
    if (!shown || dismissed) return
    contentLayout.removeCallbacks(refitRunnable)
    contentLayout.postDelayed(refitRunnable, 90)
}

/** Sesuaikan tinggi dengan isi sekarang, animasi halus. */
internal fun BottomSheet.refit() {
    if (!shown || dismissed || dragging ||
        animator?.isRunning == true
    ) {
        scheduleRefit()
        return
    }
    val desired = desiredHeight()
    val fit = fitTarget(desired)
    fitHeight = fit
    val current = sheet.layoutParams.height
    if (current > maxHeight()) {
        animateHeight(maxHeight(), null)
        return
    }
    if (userHeight > maxHeight()) userHeight = maxHeight()
    if (userHeight > 0) {
        // User sudah memilih posisi sendiri; hanya campur tangan
        // bila isi menyusut sampai posisi itu jadi kosong.
        if (desired <= maxHeight() && fit < userHeight - 2) {
            userHeight = 0
            animateHeight(fit, null)
        }
        return
    }
    if (abs(fit - current) > 2) animateHeight(fit, null)
}

internal fun BottomSheet.scrollFocusedIntoView() {
    root.postDelayed({
        val focused = root.findFocus()
        if (focused != null && !dismissed) {
            focused.requestRectangleOnScreen(
                Rect(0, 0, focused.width, focused.height), false
            )
        }
    }, 160)
}

/** Tinggi alami seluruh isi termasuk handle, belum dibatasi. */
internal fun BottomSheet.desiredHeight(): Int {
    var width = root.width
    if (width <= 0) {
        width = activity.resources.displayMetrics.widthPixels
    }
    val handle = (24 * density).roundToInt()
    return handle + naturalHeight(contentLayout, width, maxHeight())
}

/**
 * Target tinggi awal/sesuai isi: pas konten bila muat, kalau
 * konten lebih panjang dari maks, mulai dari fraksi awal caller
 * (dibatasi maks) dan sisanya scroll / bisa ditarik ke maks.
 */
internal fun BottomSheet.fitTarget(desired: Int): Int {
    val max = maxHeight()
    if (desired <= max) return max(desired, (96 * density).roundToInt())
    val initial = (rootHeight() * initialFraction).roundToInt()
    return max(min(initial, max), (rootHeight() * 0.4f).roundToInt())
}

/**
 * Ukur tinggi alami view seolah tidak dibatasi sheet: ScrollView
 * menyumbang tinggi penuh isinya, anak berbobot/MATCH_PARENT
 * diukur wrap, tinggi tetap dari LayoutParams dihormati. Berhenti
 * lebih awal begitu melewati budget (sudah pasti sheet panjang).
 */
internal fun BottomSheet.naturalHeight(view: View, width: Int, budget: Int): Int {
    // INVISIBLE juga tidak menyumbang tinggi: halaman sheet
    // yang sedang tidak aktif (sub-halaman Mode/Effort)
    // tidak boleh membuat sheet setinggi halaman lain.
    if (view.visibility != View.VISIBLE) return 0
    // Halaman sheet yang sedang ditinggalkan saat transisi
    // geser masih VISIBLE untuk animasi, tapi tidak boleh
    // ikut menentukan tinggi fit-content.
    if (view.tag == "sheet-inactive") return 0
    val params = view.layoutParams
    var margins = 0
    if (params is ViewGroup.MarginLayoutParams) {
        margins = params.topMargin + params.bottomMargin
    }
    if (params != null && params.height > 0) {
        return params.height + margins
    }
    val innerWidth = max(0, width - view.paddingLeft - view.paddingRight)
    if (view is ScrollView || view is HorizontalScrollView) {
        val group = view as ViewGroup
        val child = if (group.childCount == 0) 0
        else naturalHeight(group.getChildAt(0), innerWidth, budget)
        return child + view.paddingTop + view.paddingBottom + margins
    }
    if (view is LinearLayout) {
        val vertical = view.orientation == LinearLayout.VERTICAL
        var total = view.paddingTop + view.paddingBottom
        var widest = 0
        for (i in 0 until view.childCount) {
            val child = naturalHeight(
                view.getChildAt(i), innerWidth, budget - total
            )
            if (vertical) {
                total += child
                if (total > budget) return total + margins
            } else {
                widest = max(widest, child)
            }
        }
        return (if (vertical) total else total + widest) + margins
    }
    if (view is ViewGroup) {
        var tallest = 0
        for (i in 0 until view.childCount) {
            tallest = max(
                tallest,
                naturalHeight(view.getChildAt(i), innerWidth, budget)
            )
            if (tallest > budget) break
        }
        return tallest + view.paddingTop + view.paddingBottom + margins
    }
    if (view is TextView) {
        val text = view.text
        // Teks kode raksasa pasti lebih tinggi dari sheet maks;
        // jangan ukur penuh, cukup tandai sebagai sheet panjang.
        if (text != null && text.length > 8000) {
            return budget + 1 + margins
        }
    }
    val widthSpec = View.MeasureSpec.makeMeasureSpec(
        max(0, width), View.MeasureSpec.AT_MOST
    )
    val heightSpec = View.MeasureSpec.makeMeasureSpec(
        0, View.MeasureSpec.UNSPECIFIED
    )
    view.measure(widthSpec, heightSpec)
    return view.measuredHeight + margins
}

internal fun BottomSheet.rootHeight(): Int {
    var height = root.height
    if (height <= 0) {
        height = activity.resources.displayMetrics.heightPixels
    }
    return height
}

internal fun BottomSheet.maxHeight(): Int = (rootHeight() * 0.92f).roundToInt()

internal fun BottomSheet.halfHeight(): Int = (rootHeight() * 0.55f).roundToInt()

internal fun BottomSheet.setSheetHeight(height: Int) {
    val params = sheet.layoutParams
    params.height = max(0, min(height, rootHeight()))
    sheet.layoutParams = params
    val fraction = if (fitHeight <= 0) 0f
    else params.height / fitHeight.toFloat()
    if (!dismissed && !scrimAnimating) {
        scrim.alpha = max(0f, min(1f, fraction))
    }
}

internal fun BottomSheet.animateHeight(target: Int, end: Runnable?) {
    animator?.let {
        it.removeAllListeners()
        it.removeAllUpdateListeners()
        it.cancel()
    }
    animator = null
    val start = sheet.layoutParams.height
    if (!Motion.enabled(sheet) || start == target) {
        setSheetHeight(target)
        end?.run()
        return
    }
    val distanceDp = abs(target - start) / density
    val anim = ValueAnimator.ofInt(start, target)
    anim.duration = (140 + distanceDp * 0.35f).roundToInt()
        .coerceIn(140, 280).toLong()
    anim.interpolator = Motion.easing
    anim.addUpdateListener { a ->
        setSheetHeight(a.animatedValue as Int)
    }
    anim.addListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) {
            if (animator === anim) animator = null
            end?.run()
        }
    })
    animator = anim
    anim.start()
}

/**
 * Scrollable vertikal terdalam di bawah titik sentuh, ditemukan
 * otomatis dari pohon view isi. Ini penting: caller yang membuat
 * ScrollView sendiri (mis. picker versi) lupa registerScrollable
 * membuat contentAtTop selalu true, sehingga tarik turun untuk
 * scroll balik ke atas malah dicuri drag sheet dan daftar
 * nyangkut tidak bisa kembali ke item atas.
 */
internal fun BottomSheet.touchedScrollable(rawX: Float, rawY: Float): View? {
    findScrollable(contentLayout, rawX, rawY)?.let { return it }
    for (view in scrollables) {
        if (view.isAttachedToWindow &&
            view.visibility == View.VISIBLE &&
            containsRaw(view, rawX, rawY)
        ) {
            return view
        }
    }
    return null
}

internal fun BottomSheet.findScrollable(view: View, rawX: Float, rawY: Float): View? {
    if (view.visibility != View.VISIBLE || !containsRaw(view, rawX, rawY)) {
        return null
    }
    if (view is ViewGroup) {
        for (i in view.childCount - 1 downTo 0) {
            findScrollable(view.getChildAt(i), rawX, rawY)?.let {
                return it
            }
        }
    }
    return if (view is ScrollView) view else null
}

internal fun BottomSheet.containsRaw(view: View, rawX: Float, rawY: Float): Boolean {
    view.getLocationOnScreen(locationScratch)
    return rawX >= locationScratch[0] &&
        rawX < locationScratch[0] + view.width &&
        rawY >= locationScratch[1] &&
        rawY < locationScratch[1] + view.height
}

internal fun BottomSheet.contentAtTop(touched: View?): Boolean =
    touched == null || !touched.canScrollVertically(-1)

/**
 * Scrollable yang bersarang di dalam ScrollView lain (mis. list
 * model di dalam form): sentuhannya milik list itu sendiri,
 * tidak pernah jadi drag sheet walau list sudah di paling atas.
 */
internal fun BottomSheet.isNestedScrollable(touched: View?): Boolean {
    if (touched == null) return false
    var parent: ViewParent? = touched.parent
    while (parent is View) {
        if (parent is ScrollView) return true
        parent = parent.parent
    }
    return false
}
