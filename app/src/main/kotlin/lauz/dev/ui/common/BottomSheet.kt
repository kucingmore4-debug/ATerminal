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

/**
 * Bottom sheet yang bisa ditarik naik-turun bebas pakai handle garis
 * di tengah atas, tanpa dependensi Material. Tingginya menyesuaikan
 * isi: sheet pendek pas seisi kontennya tanpa ruang kosong, sheet
 * panjang dibatasi 92% layar dan isinya yang scroll. Snap hanya ke
 * posisi yang memang terisi konten; isi berubah (details dibuka,
 * filter menyusut, hasil async datang) tinggi menyesuaikan lagi.
 * Tarik jauh ke bawah atau tap scrim untuk menutup. Drag dari
 * handle/header selalu jalan; drag dari isi hanya mengambil alih
 * saat isi scrollable-nya sudah di paling atas (tarik turun) atau
 * sheet masih bisa membesar (tarik naik memperbesar sheet dulu).
 */
class BottomSheet(
    internal val activity: Activity,
    internal val initialFraction: Float
) {
    internal val dialog: Dialog
    internal val root: FrameLayout
    internal val scrim: View
    internal val sheet: SheetLayout
    internal val contentLayout: LinearLayout
    internal val scrollables = ArrayList<View>()
    internal val density: Float
    internal var cancelable = true
    internal var onDismiss: Runnable? = null
    internal var dismissed = false
    internal var animator: ValueAnimator? = null
    internal var shown = false
    internal var dragging = false
    internal var dismissCallbackDone = false
    internal var layoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    internal var fitHeight = 0
    internal var userHeight = 0
    internal var lastRootHeight = 0
    internal var scrimAnimating = false
    internal val locationScratch = IntArray(2)
    internal val refitRunnable = Runnable { refit() }

    init {
        density = activity.resources.displayMetrics.density
        dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(false)

        root = FrameLayout(activity)
        scrim = View(activity)
        scrim.setBackgroundColor(Color.argb(153, 0, 0, 0))
        scrim.alpha = 0f
        scrim.setOnClickListener {
            if (cancelable) dismiss()
        }
        root.addView(
            scrim, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        sheet = SheetLayout(activity)
        sheet.orientation = LinearLayout.VERTICAL
        val bg = GradientDrawable()
        bg.setColor(0xE60B0B10.toInt())
        bg.setStroke(max(1, density.roundToInt()), 0x2EFFFFFF)
        val radius = 20 * density
        bg.cornerRadii = floatArrayOf(
            radius, radius, radius, radius, 0f, 0f, 0f, 0f
        )
        sheet.background = bg
        sheet.elevation = 16 * density

        // Handle garis di tengah atas, area sentuhnya lega.
        val handleArea = FrameLayout(activity)
        val handle = View(activity)
        val handleBg = GradientDrawable()
        handleBg.setColor(0x59FFFFFF)
        handleBg.cornerRadius = 3 * density
        handle.background = handleBg
        val handleParams = FrameLayout.LayoutParams(
            (44 * density).roundToInt(), (5 * density).roundToInt()
        )
        handleParams.gravity = Gravity.CENTER
        handleArea.addView(handle, handleParams)
        sheet.addView(
            handleArea, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (24 * density).roundToInt()
            )
        )

        contentLayout = LinearLayout(activity)
        contentLayout.orientation = LinearLayout.VERTICAL
        sheet.addView(
            contentLayout, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )

        val sheetParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0
        )
        sheetParams.gravity = Gravity.BOTTOM
        root.addView(sheet, sheetParams)
        dialog.setContentView(root)
        val window = dialog.window
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent)
            window.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            window.setGravity(Gravity.BOTTOM)
            window.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            )
            window.setDimAmount(0f)
        }
        // Isi berubah atau keyboard mengubah tinggi window: sesuaikan
        // lagi tinggi sheet, digabung (debounce) supaya tidak ukur
        // ulang tiap frame animasi/scroll.
        layoutListener = ViewTreeObserver.OnGlobalLayoutListener {
            scheduleRefit()
        }
        contentLayout.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
        root.addOnLayoutChangeListener { _, _, top, _, bottom,
                                         _, oldTop, _, oldBottom ->
            val height = bottom - top
            if (height != lastRootHeight) {
                val shrank = lastRootHeight > 0 && height < lastRootHeight
                lastRootHeight = height
                scheduleRefit()
                if (shrank) scrollFocusedIntoView()
            }
        }
        dialog.setOnDismissListener {
            dismissed = true
            cleanup()
            runDismissCallback()
        }
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK &&
                event.action == KeyEvent.ACTION_UP
            ) {
                if (cancelable) dismiss()
                true
            } else {
                false
            }
        }
    }

    /** Isi sheet di bawah handle; caller menambahkan view ke sini. */
    fun content(): LinearLayout = contentLayout

    /**
     * Bungkus isi panjang dalam ScrollView yang kooperatif dengan drag
     * sheet. Mengembalikan LinearLayout isi (sudah ber-padding) untuk
     * diisi caller.
     */
    fun scrollContent(paddingDp: Int): LinearLayout {
        val scroll = ScrollView(activity)
        scroll.isVerticalScrollBarEnabled = false
        scroll.isFillViewport = true
        val inner = LinearLayout(activity)
        inner.orientation = LinearLayout.VERTICAL
        val pad = (paddingDp * density).roundToInt()
        inner.setPadding(pad, 0, pad, pad)
        scroll.addView(
            inner, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        contentLayout.addView(
            scroll, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )
        registerScrollable(scroll)
        return inner
    }

    /** Daftarkan view scrollable isi supaya drag tidak rebutan. */
    fun registerScrollable(view: View?) {
        if (view != null && !scrollables.contains(view)) {
            scrollables.add(view)
        }
    }

    /** Garis pemisah tipis antar item daftar di dalam sheet. */
    fun divider(): View {
        val line = View(activity)
        line.setBackgroundColor(0x1FFFFFFF)
        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            max(1, density.roundToInt())
        )
        params.leftMargin = (12 * density).roundToInt()
        params.rightMargin = (12 * density).roundToInt()
        params.topMargin = (2 * density).roundToInt()
        params.bottomMargin = (2 * density).roundToInt()
        line.layoutParams = params
        return line
    }

    private fun runDismissCallback() {
        if (dismissCallbackDone) return
        dismissCallbackDone = true
        onDismiss?.run()
    }

    internal fun stopScrimAnimation() {
        scrim.animate().cancel()
        scrimAnimating = false
        if (!dismissed && fitHeight > 0) {
            scrim.alpha = (sheet.layoutParams.height /
                fitHeight.toFloat()).coerceIn(0f, 1f)
        }
    }

    private fun fadeScrimOut() {
        scrimAnimating = true
        if (Motion.enabled(scrim)) {
            scrim.animate().alpha(0f).setDuration(200)
                .setInterpolator(Motion.easing)
                .withStartAction(null)
                .withEndAction { scrimAnimating = false }
                .start()
        } else {
            scrim.alpha = 0f
            scrimAnimating = false
        }
    }

    private fun cleanup() {
        contentLayout.removeCallbacks(refitRunnable)
        scrim.animate().cancel()
        scrimAnimating = false
        animator?.let {
            it.removeAllListeners()
            it.removeAllUpdateListeners()
            it.cancel()
        }
        animator = null
        val listener = layoutListener
        if (listener != null && contentLayout.viewTreeObserver.isAlive) {
            contentLayout.viewTreeObserver
                .removeOnGlobalLayoutListener(listener)
        }
        layoutListener = null
    }

    fun setOnDismiss(onDismiss: Runnable?) {
        this.onDismiss = onDismiss
    }

    fun setCancelable(value: Boolean) {
        cancelable = value
        dialog.setCancelable(value)
    }

    fun isShowing(): Boolean = dialog.isShowing && !dismissed

    fun show() {
        if (shown || dismissed || dialog.isShowing) return
        dialog.show()
        shown = true
        root.post {
            if (!dismissed) {
                fitHeight = fitTarget(desiredHeight())
                scrimAnimating = true
                scrim.alpha = 0f
                setSheetHeight(
                    min((64 * density).roundToInt(), fitHeight / 3)
                )
                if (Motion.enabled(scrim)) {
                    scrim.animate().alpha(1f).setDuration(240)
                        .setInterpolator(Motion.easing)
                        .withStartAction(null)
                        .withEndAction { scrimAnimating = false }
                        .start()
                } else {
                    scrim.alpha = 1f
                    scrimAnimating = false
                }
                animateHeight(fitHeight, null)
            }
        }
    }

    fun dismiss() {
        if (dismissed) {
            if (dialog.isShowing && animator?.isRunning != true) {
                fadeScrimOut()
                animateHeight(0) {
                    if (dialog.isShowing) dialog.dismiss()
                }
            }
            return
        }
        dismissed = true
        cleanup()
        runDismissCallback()
        fadeScrimOut()
        animateHeight(0) {
            if (dialog.isShowing) dialog.dismiss()
        }
    }

    /**
     * Perbesar sebatas isi, mis. saat keyboard pencarian muncul atau
     * details dibuka: sheet panjang ke maks, sheet pendek tetap pas
     * kontennya, tidak dipaksa full kosong.
     */
    /** Fit-content ke isi yang sedang terlihat sekarang,
     *  animasi halus. Untuk sheet berhalaman (Select model
     *  -> Mode/Effort): tinggi mengikuti halaman aktif. */
    fun refitToContent() {
        userHeight = 0
        refit()
    }

    fun expandFull() {
        if (dismissed || !shown) return
        val desired = desiredHeight()
        fitHeight = fitTarget(desired)
        val target = if (desired > maxHeight()) maxHeight() else fitHeight
        userHeight = target
        animateHeight(target, null)
    }

    internal inner class SheetLayout(activity: Activity) : LinearLayout(activity) {
        private val touchSlop: Int =
            ViewConfiguration.get(activity).scaledTouchSlop
        private var downY = 0f
        private var downX = 0f
        private var startHeight = 0
        private var dragDesired = 0
        private var headerDrag = false
        private var touchedScroll: View? = null
        private var velocity: VelocityTracker? = null

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = event.rawY
                    downX = event.rawX
                    startHeight = layoutParams.height
                    dragDesired = desiredHeight()
                    dragging = false
                    animator?.let {
                        if (it.isRunning) {
                            it.removeAllListeners()
                            it.removeAllUpdateListeners()
                            it.cancel()
                        }
                    }
                    stopScrimAnimation()
                    touchedScroll = touchedScrollable(event.rawX, event.rawY)
                    // Handle + header atas: selalu boleh drag.
                    headerDrag = event.y < 68 * density
                    velocity?.recycle()
                    velocity = VelocityTracker.obtain()
                    velocity?.addMovement(event)
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    velocity?.addMovement(event)
                    val dy = event.rawY - downY
                    val dx = event.rawX - downX
                    if (abs(dy) < touchSlop || abs(dy) < abs(dx)) {
                        return false
                    }
                    val pullDown = dy > 0
                    // Tarik naik dari isi selalu milik scroll konten,
                    // bukan memperbesar sheet; memperbesar hanya dari
                    // handle/header. Tarik turun hanya diambil sheet
                    // bila scrollable yang disentuh sudah di paling
                    // atas, selain itu konten scroll balik ke atas.
                    if (headerDrag ||
                        (pullDown && contentAtTop(touchedScroll) &&
                            !isNestedScrollable(touchedScroll))
                    ) {
                        dragging = true
                        parent.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                    return false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    velocity?.recycle()
                    velocity = null
                    return false
                }
                else -> return false
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            velocity?.addMovement(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = event.rawY
                    downX = event.rawX
                    startHeight = layoutParams.height
                    dragDesired = desiredHeight()
                    headerDrag = event.y < 68 * density
                    stopScrimAnimation()
                    if (velocity == null) {
                        velocity = VelocityTracker.obtain()
                    }
                    animator?.let {
                        if (it.isRunning) {
                            it.removeAllListeners()
                            it.removeAllUpdateListeners()
                            it.cancel()
                        }
                    }
                    dragging = true
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging) return false
                    val dy = event.rawY - downY
                    var height = (startHeight - dy).roundToInt()
                    // Tarik melewati tinggi isi terasa berat, bukan
                    // kaku, dan sheet pendek tidak bisa ditarik ke
                    // posisi kosong.
                    val cap = min(dragDesired, maxHeight())
                    if (height > cap) {
                        height = cap + (height - cap) / 4
                    }
                    setSheetHeight(height)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!dragging) return false
                    dragging = false
                    var vy = 0f
                    velocity?.let {
                        it.computeCurrentVelocity(1000)
                        vy = it.yVelocity
                        it.recycle()
                        velocity = null
                    }
                    settle(layoutParams.height, vy)
                    return true
                }
                else -> return false
            }
        }

        private fun settle(height: Int, vy: Float) {
            if (dismissed) {
                dismiss()
                return
            }
            val desired = if (dragDesired > 0) dragDesired else desiredHeight()
            val max = maxHeight()
            val scrollable = desired > max
            val fit = fitTarget(desired)
            fitHeight = fit
            val flingDown = vy > 1400 * density
            val flingUp = vy < -1400 * density
            val dismissBelow = min(
                (fit * 0.55f).roundToInt(), (rootHeight() * 0.35f).roundToInt()
            )
            if (cancelable && (height < dismissBelow ||
                    (flingDown && height < rootHeight() * 0.75f &&
                        !(scrollable && height > halfHeight())))
            ) {
                dismiss()
                return
            }
            val target: Int = when {
                !scrollable -> fit // Isi muat semua: satu-satunya posisi adalah pas isi.
                flingUp -> max
                flingDown -> halfHeight()
                else -> {
                    val snaps = intArrayOf(halfHeight(), fit, max)
                    var best = snaps[0]
                    var bestDistance = Int.MAX_VALUE
                    for (snap in snaps) {
                        val distance = abs(snap - height)
                        if (distance < bestDistance) {
                            bestDistance = distance
                            best = snap
                        }
                    }
                    best
                }
            }
            userHeight = if (target == fit) 0 else target
            animateHeight(target, null)
        }
    }
}
