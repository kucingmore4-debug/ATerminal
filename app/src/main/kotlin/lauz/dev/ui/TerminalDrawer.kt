package lauz.dev.ui

import android.app.Dialog
import android.view.Gravity
import android.view.animation.DecelerateInterpolator
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import lauz.dev.R
import lauz.dev.data.rootfs.*
import lauz.dev.data.toolchain.Toolchain
import lauz.dev.service.TerminalService
import lauz.dev.ui.agents.AgentsController
import lauz.dev.ui.common.BottomSheet
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal fun MainActivity.setupDrawer() {
    drawerScrim.setOnClickListener { closeDrawer() }
    findViewById<View>(R.id.drawerClose).setOnClickListener { closeDrawer() }
    findViewById<View>(R.id.drawerAdd).setOnClickListener { addSession() }
    findViewById<View>(R.id.drawerKillAll).setOnClickListener {
        if (sessions.isEmpty()) {
            showSnackbar("No active sessions")
            return@setOnClickListener
        }
        showConfirmDialog(
            R.drawable.ic_trash, "Close all sessions?",
            "${sessions.size} session(s) will be stopped. " +
                "Processes inside them will stop too.",
            "Close all", true
        ) {
            stopSessionAndService()
            closeDrawer()
            // showScreen sudah refreshStatus; jangan dobel.
            showScreen(SCREEN_HOME)
            showSnackbar("All sessions closed")
        }
    }
    rebuildSessionList()
}

internal fun MainActivity.drawerWidthPx(): Int =
    if (drawer.width > 0) drawer.width
    else (248 * resources.displayMetrics.density).toInt()

internal fun MainActivity.setDrawerOffset(translationX: Float) {
    val width = drawerWidthPx().toFloat()
    val clamped = max(-width, min(0f, translationX))
    drawer.translationX = clamped
    drawerScrim.alpha = 1f + clamped / width
}

internal fun MainActivity.hideDrawerNow() {
    if (!drawerReady()) return
    drawerDragging = false
    drawerEdgeTouch = false
    drawerClosing = false
    drawer.animate().cancel()
    drawerScrim.animate().cancel()
    // End-action closeDrawer lama tidak boleh hidup lagi di
    // animasi berikutnya.
    drawer.animate().withEndAction(null)
    drawerScrim.animate().withEndAction(null)
    drawer.visibility = View.GONE
    drawerScrim.visibility = View.GONE
    drawer.translationX = 0f
    drawerScrim.alpha = 1f
}

internal fun MainActivity.openDrawer() {
    if (currentScreen != SCREEN_TERMINAL) return
    hideKeyboard()
    drawerClosing = false
    animateDrawerRows = true
    // Drawer harus VISIBLE dulu supaya rebuild tidak ditunda;
    // offset awal menyembunyikannya di luar layar.
    drawerScrim.visibility = View.VISIBLE
    drawer.visibility = View.VISIBLE
    setDrawerOffset(-drawerWidthPx().toFloat())
    rebuildSessionList()
    animateDrawerRows = false
    drawer.animate().cancel()
    drawerScrim.animate().cancel()
    drawer.animate().translationX(0f).setDuration(220)
        .setInterpolator(DecelerateInterpolator())
        .withEndAction(null).start()
    drawerScrim.animate().alpha(1f).setDuration(220)
        .setInterpolator(DecelerateInterpolator())
        .withEndAction(null).start()
}

internal fun MainActivity.closeDrawer() {
    if (!drawerReady() ||
        drawer.visibility != View.VISIBLE || drawerClosing
    ) {
        return
    }
    drawerClosing = true
    drawer.animate().cancel()
    drawerScrim.animate().cancel()
    drawerScrim.animate().alpha(0f).setDuration(180)
        .setInterpolator(DecelerateInterpolator())
        .withEndAction(null).start()
    drawer.animate().translationX(-drawerWidthPx().toFloat())
        .setDuration(180)
        .setInterpolator(DecelerateInterpolator())
        .withEndAction {
            // Hanya sembunyi bila tidak dibuka lagi di tengah jalan.
            if (drawerClosing) {
                drawerClosing = false
                drawer.visibility = View.GONE
                drawerScrim.visibility = View.GONE
                drawer.translationX = 0f
                drawerScrim.alpha = 1f
            }
        }.start()
}

/**
 * Drawer bisa digeser bebas kiri-kanan mengikuti jari:
 * - tertutup: swipe dari tepi kiri layar untuk membuka
 * - terbuka: geser drawer/scrim ke kiri untuk menutup,
 *   atau geser balik ke kanan untuk membuka penuh lagi
 * Lepas jari: melewati 35% lebar -> terbuka, kurang -> tertutup.
 * Geseran vertikal (scroll daftar session, scroll terminal)
 * tidak diganggu.
 *
 * Extension tidak bisa memanggil super.dispatchTouchEvent, jadi core
 * meneruskannya sebagai [superDispatch]:
 * `override fun dispatchTouchEvent(e: MotionEvent) =
 *     handleDrawerTouch(e) { super.dispatchTouchEvent(it) }`
 */
internal fun MainActivity.handleDrawerTouch(
    event: MotionEvent,
    superDispatch: (MotionEvent) -> Boolean
): Boolean {
    if (currentScreen != SCREEN_TERMINAL) {
        drawerDragging = false
        drawerEdgeTouch = false
        return superDispatch(event)
    }
    val density = resources.displayMetrics.density
    when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            drawerDownX = event.x
            drawerDownY = event.y
            drawerDragging = false
            drawerEdgeTouch = drawer.visibility != View.VISIBLE &&
                event.x < 28 * density
            drawerStartX = if (drawer.visibility == View.VISIBLE)
                drawer.translationX else -drawerWidthPx().toFloat()
        }
        MotionEvent.ACTION_MOVE -> {
            val dx = event.x - drawerDownX
            val dy = event.y - drawerDownY
            if (!drawerDragging &&
                abs(dx) > 12 * density &&
                abs(dx) > abs(dy) * 1.4f &&
                (drawerEdgeTouch || drawer.visibility == View.VISIBLE)
            ) {
                drawerDragging = true
                drawerClosing = false
                hideKeyboard()
                if (drawer.visibility != View.VISIBLE) {
                    drawerScrim.visibility = View.VISIBLE
                    drawer.visibility = View.VISIBLE
                    rebuildSessionList()
                }
                drawer.animate().cancel()
                drawerScrim.animate().cancel()
                // Batalkan sentuhan yang sedang berjalan di anak
                // (klik tombol / scroll) supaya tidak ikut terpicu.
                val cancel = MotionEvent.obtain(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                superDispatch(cancel)
                cancel.recycle()
            }
            if (drawerDragging) {
                setDrawerOffset(drawerStartX + dx)
                return true
            }
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
            if (drawerDragging) {
                drawerDragging = false
                val opened = drawerWidthPx() + drawer.translationX
                if (opened > drawerWidthPx() * 0.35f) {
                    drawerClosing = false
                    drawerScrim.animate().alpha(1f).setDuration(160)
                        .setInterpolator(DecelerateInterpolator())
                        .withEndAction(null).start()
                    drawer.animate().translationX(0f)
                        .setDuration(160)
                        .setInterpolator(DecelerateInterpolator())
                        .withEndAction(null).start()
                } else {
                    closeDrawer()
                }
                return true
            }
        }
        else -> Unit
    }
    return superDispatch(event)
}

/** Isi yang benar-benar dirender drawer, untuk skip rebuild sia-sia. */
internal fun MainActivity.drawerSignatureNow(): String {
    val sb = StringBuilder()
    sb.append(activeIndex).append('|').append(runningCount())
    for (entry in sessions) {
        sb.append('|').append(entry.name)
            .append(':').append(entry.session.isRunning)
            .append(':').append(entry.session.title ?: "")
    }
    return sb.toString()
}

internal fun MainActivity.sessionSubtitle(entry: Entry): String {
    val title = entry.session.title
    return if (entry.session.isRunning) {
        if (!title.isNullOrEmpty()) title else "root@ubuntu · bash"
    } else {
        "Stopped"
    }
}

/**
 * Judul shell berubah: update subtitle/dot di tempat. Rebuild penuh
 * (removeAllViews + buat ulang semua row) hanya bila struktur
 * daftar berubah. Dipanggil dari onTitleChanged yang bisa sangat
 * sering saat program mengeluarkan OSC title beruntun.
 */
internal fun MainActivity.updateSessionTitles() {
    if (!drawerReady() ||
        drawer.visibility != View.VISIBLE || drawerClosing
    ) {
        return
    }
    if (sessions.isEmpty() || sessionList.childCount != sessions.size) {
        rebuildSessionList()
        return
    }
    drawerCount.setTextIfChanged("${runningCount()} active session(s)")
    for (i in sessions.indices) {
        val row = sessionList.getChildAt(i) as? LinearLayout ?: continue
        if (row.childCount < 2) continue
        val entry = sessions[i]
        row.getChildAt(0).setBackgroundResource(
            if (entry.session.isRunning) R.drawable.dot_green
            else R.drawable.dot_gray
        )
        val texts = row.getChildAt(1) as? LinearLayout ?: continue
        if (texts.childCount < 2) continue
        (texts.getChildAt(1) as? TextView)
            ?.setTextIfChanged(sessionSubtitle(entry))
    }
    drawerSignature = drawerSignatureNow()
}

internal fun MainActivity.rebuildSessionList() {
    if (!sessionListReady()) return
    val signature = drawerSignatureNow()
    if (signature == drawerSignature) return
    // Drawer sembunyi/sedang menutup: tunda sampai dibuka lagi
    // (openDrawer/drag-start memanggil rebuild saat VISIBLE).
    // Signature sengaja tidak disimpan supaya rebuild berikutnya
    // benar-benar jalan.
    if (!drawerReady() ||
        drawer.visibility != View.VISIBLE || drawerClosing
    ) {
        return
    }
    drawerSignature = signature
    sessionList.removeAllViews()
    drawerCount.setTextIfChanged("${runningCount()} active session(s)")
    val density = resources.displayMetrics.density
    if (sessions.isEmpty()) {
        val empty = TextView(this)
        empty.text = "No sessions yet.\nTap New session to start."
        empty.setTextColor(getColor(R.color.text_faint))
        empty.textSize = 13f
        empty.typeface = font("sans")
        empty.setLineSpacing(0f, 1.4f)
        empty.setPadding(4, (16 * density).toInt(), 4, 0)
        sessionList.addView(empty)
        return
    }
    val primaryColor = getColor(R.color.text_primary)
    val faintColor = getColor(R.color.text_faint)
    val redColor = getColor(R.color.status_red)
    val pad = (11 * density).toInt()
    val dotSize = (9 * density).toInt()
    val btn = (40 * density).toInt()
    for (i in sessions.indices) {
        val index = i
        val entry = sessions[i]
        val active = i == activeIndex
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setBackgroundResource(
            if (active) R.drawable.bg_session_active
            else R.drawable.bg_session_row
        )
        row.setPadding(pad, pad, pad, pad)
        val rowParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        rowParams.setMargins(0, 0, 0, (8 * density).toInt())
        row.layoutParams = rowParams
        val dot = View(this)
        dot.layoutParams = LinearLayout.LayoutParams(dotSize, dotSize)
        dot.setBackgroundResource(
            if (entry.session.isRunning) R.drawable.dot_green
            else R.drawable.dot_gray
        )
        row.addView(dot)
        val texts = LinearLayout(this)
        texts.orientation = LinearLayout.VERTICAL
        val textParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        )
        textParams.marginStart = (12 * density).toInt()
        texts.layoutParams = textParams
        val name = TextView(this)
        name.text = entry.name
        name.setTextColor(primaryColor)
        name.textSize = 14f
        name.typeface = font("sansm")
        name.isSingleLine = true
        name.ellipsize = android.text.TextUtils.TruncateAt.END
        texts.addView(name)
        val sub = TextView(this)
        sub.text = sessionSubtitle(entry)
        sub.setTextColor(faintColor)
        sub.textSize = 12f
        sub.typeface = font("sans")
        sub.isSingleLine = true
        sub.ellipsize = android.text.TextUtils.TruncateAt.END
        texts.addView(sub)
        row.addView(texts)
        val delete = TextView(this)
        delete.text = "✕"
        delete.setTextColor(redColor)
        delete.textSize = 15f
        delete.gravity = Gravity.CENTER
        delete.layoutParams = LinearLayout.LayoutParams(btn, btn)
        delete.setBackgroundResource(R.drawable.bg_row_ripple)
        delete.setOnClickListener { deleteSession(index) }
        row.addView(delete)
        row.setOnClickListener { switchSession(index) }
        row.setOnLongClickListener {
            renameSession(index)
            true
        }
        if (animateDrawerRows) {
            // Hanya saat drawer dibuka lewat tombol, bukan tiap
            // rebuild. Duration scale sistem dihormati animator.
            row.alpha = 0f
            row.translationX = -dp(14f).toFloat()
            row.animate().alpha(1f).translationX(0f)
                .setDuration(200)
                .setStartDelay(minOf(i * 35L, 245L))
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
        sessionList.addView(row)
    }
}

internal fun MainActivity.switchSession(index: Int) {
    if (index < 0 || index >= sessions.size) return
    activeIndex = index
    closeDrawer()
    showScreen(SCREEN_TERMINAL)
    terminalView.attachSession(activeSession())
    terminalView.requestFocus()
    terminalView.onScreenUpdated()
    // Rebuild ditunda sampai drawer dibuka lagi (sedang menutup);
    // showScreen di atas sudah refreshStatus.
    rebuildSessionList()
}

internal fun MainActivity.deleteSession(index: Int) {
    if (index < 0 || index >= sessions.size) return
    val entry = sessions[index]
    showConfirmDialog(
        R.drawable.ic_trash, "Delete ${entry.name}?",
        "This session will be stopped, along with its processes.",
        "Delete", true
    ) {
        // Cari ulang index: daftar bisa berubah selama dialog tampil.
        val current = sessions.indexOf(entry)
        if (current < 0) return@showConfirmDialog
        suppressFinish.add(entry.session)
        entry.session.finishIfRunning()
        sessions.removeAt(current)
        if (activeIndex > current) activeIndex--
        if (activeIndex >= sessions.size) {
            activeIndex = sessions.size - 1
        }
        if (sessions.isEmpty()) {
            TerminalService.stop(this)
            closeDrawer()
            showScreen(SCREEN_HOME)
        } else if (activeSession() != null) {
            terminalView.attachSession(activeSession())
        }
        rebuildSessionList()
        refreshStatus()
        showSnackbar("${entry.name} deleted")
    }
}

internal fun MainActivity.renameSession(index: Int) {
    if (index < 0 || index >= sessions.size) return
    val entry = sessions[index]
    val dialog = Dialog(this, R.style.AppDialog)
    dialog.setContentView(R.layout.dialog_rename)
    applyFonts(dialog.findViewById(android.R.id.content))
    val window: Window? = dialog.window
    if (window != null) {
        val width = (resources.displayMetrics.widthPixels * 0.88).toInt()
        window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        window.setGravity(Gravity.CENTER)
    }
    val input = dialog.findViewById<EditText>(R.id.renameInput)
    input.setText(entry.name)
    input.setSelection(entry.name.length)
    dialog.findViewById<View>(R.id.renameCancel)
        .setOnClickListener { dialog.dismiss() }
    dialog.findViewById<View>(R.id.renameSave).setOnClickListener {
        val name = input.text.toString().trim()
        if (name.isNotEmpty() && name != entry.name) {
            entry.name = name
            // Rename tidak mengubah status distro/session count:
            // cukup daftar drawer, tanpa refreshStatus disk.
            rebuildSessionList()
        }
        dialog.dismiss()
    }
    dialog.show()
    // Masuk halus murah; duration scale sistem dihormati animator.
    val content = dialog.findViewById<View>(android.R.id.content)
    content.alpha = 0f
    content.scaleX = 0.96f
    content.scaleY = 0.96f
    content.animate().alpha(1f).scaleX(1f).scaleY(1f)
        .setDuration(180)
        .setInterpolator(DecelerateInterpolator())
        .start()
    input.requestFocus()
}
