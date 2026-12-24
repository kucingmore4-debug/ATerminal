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
import lauz.dev.ui.agents.onVoiceResult
import lauz.dev.ui.agents.onAttachmentPicked
import lauz.dev.ui.agents.stopForDistroChange
import lauz.dev.ui.common.BottomSheet

internal const val TAG = "ATerminal"
internal const val SCREEN_HOME = 0
internal const val SCREEN_TERMINAL = 1
internal const val SCREEN_AGENTS = 2
internal const val SCREEN_SETTINGS = 3

internal class Entry(
    @JvmField val session: TerminalSession,
    @JvmField var name: String
)

// Session hidup di state statis (top-level) supaya tetap jalan saat
// pindah layar / activity dibuat ulang, dibantu foreground service.
// Top-level internal: file extension section lain di package yang sama
// bisa mengaksesnya tanpa kualifikasi, sama seperti di Java.
internal val sessions: MutableList<Entry> = ArrayList()
internal val suppressFinish: MutableSet<TerminalSession> = HashSet()
internal var activeIndex = -1
internal var currentActivity: WeakReference<MainActivity>? = null

/**
 * Satu activity, tiga layar: Welcome, Terminal, Settings.
 * Banyak session proot sekaligus, dikelola lewat drawer.
 * Session hidup di field statis supaya tetap jalan saat pindah
 * layar / activity dibuat ulang, dibantu foreground service.
 *
 * Method section lain (drawer, settings, toolchain, install, dst.)
 * adalah extension `internal fun MainActivity.nama(...)` di file
 * terpisah dalam package ini; field di sini internal supaya bisa
 * diakses extension tersebut.
 */
class MainActivity : Activity(), TerminalViewClient, TerminalSessionClient {
    internal fun drawerReady(): Boolean = ::drawer.isInitialized
    internal fun sessionListReady(): Boolean = ::sessionList.isInitialized
    internal fun overlayReady(): Boolean = ::overlay.isInitialized
    internal fun distroVersionReady(): Boolean =
        ::distroVersionText.isInitialized
    internal fun toolchainButtonReady(): Boolean =
        ::toolchainInstallButton.isInitialized

    internal val executor: ExecutorService = Executors.newSingleThreadExecutor()

    // Status (disk/JSON/StatFs) dan hitung ukuran rootfs jalan di sini,
    // bukan main thread dan bukan executor install: refresh saat
    // switch/resume tidak boleh antre di belakang install yang lama,
    // dan hitung ukuran tidak boleh menahan refresh status.
    internal val statusExecutor: ExecutorService =
        Executors.newFixedThreadPool(2) { runnable ->
            Thread(runnable, "status-refresh").apply { isDaemon = true }
        }
    internal lateinit var prefs: SharedPreferences
    internal var currentScreen = SCREEN_HOME
    internal var installing = false
    internal var deletingDistro = false

    // Cache status terakhir dari background load (InstallFlow).
    // null/false = belum pernah dimuat; UI memakai default layout
    // sampai load pertama selesai, bukan menebak "Not installed".
    internal var statusCacheLoaded = false
    internal var cachedInstalled: Boolean? = null
    internal var cachedInstalledVersion: RootfsInstaller.Version? = null
    internal var cachedStorageFree = -1L
    internal var lastStatusLoadMs = 0L
    internal var statusLoadInFlight = false
    internal var statusLoadPendingForce = false
    internal var busyRecheckScheduled = false
    internal var toolchainCacheLoaded = false
    internal val cachedToolchainInstalled: Array<String?> = arrayOfNulls(2)
    internal val cachedToolchainLatest: Array<String?> = arrayOfNulls(2)
    internal var cachedToolchainAnyInstalled = false
    internal var cachedToolchainAllLatest = false
    internal var cachedToolchainAnyUpdate = false
    internal val cachedToolchainHasUpdate = BooleanArray(2)
    internal var cachedToolchainUpdateLabel = ""
    internal var toolchainChecking = false
    internal var toolchainVersionsLoading = false
    internal var activeToolchainSheet: BottomSheet? = null
    internal var lastInstallStageIndex = -1
    internal var overlayAnimToken = 0
    internal var drawerSignature: String? = null
    internal var drawerClosing = false
    internal var animateDrawerRows = false
    internal var uptimeRunnable: Runnable? = null
    private var vibratorCache: Vibrator? = null
    internal var ctrlDown = false
    internal var altDown = false
    internal var ctrlButton: Button? = null
    internal var altButton: Button? = null
    internal var fontSizePx = 0
    internal var cachedRootfsSize = -1L
    internal var lastSizeCalcMs = 0L
    internal lateinit var snackbarText: TextView
    internal lateinit var drawer: View
    internal lateinit var bottomNav: View
    internal lateinit var contentFrame: View
    internal var keyboardOpen = false
    internal lateinit var drawerScrim: View
    internal var drawerDownX = 0f
    internal var drawerDownY = 0f
    internal var drawerStartX = 0f
    internal var drawerDragging = false
    internal var drawerEdgeTouch = false
    internal lateinit var sessionList: LinearLayout
    internal lateinit var drawerCount: TextView
    internal val uiHandler = Handler(Looper.getMainLooper())
    internal var navMarginAnimator: ValueAnimator? = null

    // Layar
    internal lateinit var screenHome: View
    internal lateinit var screenTerminal: View
    internal lateinit var screenAgents: View
    internal lateinit var screenAgentChat: View
    internal lateinit var screenSettings: View
    internal var agentsController: AgentsController? = null
    internal val navItems: Array<View?> = arrayOfNulls(4)
    internal val navPills: Array<View?> = arrayOfNulls(4)
    internal val navIcons: Array<TextView?> = arrayOfNulls(4)
    internal var navAgentsIcon: ImageView? = null
    internal var navSettingsIcon: ImageView? = null
    internal lateinit var homeUptime: TextView
    internal lateinit var homeSessionSub: TextView
    internal lateinit var distroShaText: TextView
    internal lateinit var distroVersionText: TextView
    internal val fontCache: MutableMap<String, Typeface> = HashMap()
    internal val navLabels: Array<TextView?> = arrayOfNulls(4)

    // Home
    internal lateinit var homeStatusDot: View
    internal lateinit var homeStatusText: TextView
    internal lateinit var homeRootfsSize: TextView
    internal lateinit var homeSessionStatus: TextView
    internal lateinit var homeStorageFree: TextView
    internal lateinit var homeOpenButton: Button

    // Distro
    internal lateinit var distroStatusDot: View
    internal lateinit var distroStatusText: TextView
    internal lateinit var distroDetailSize: TextView
    internal lateinit var distroReinstallButton: Button
    internal lateinit var distroDeleteButton: Button
    internal lateinit var distroDangerZone: View

    // Terminal
    internal lateinit var terminalView: TerminalView
    internal lateinit var extraKeysBox: View

    // Overlay
    internal lateinit var overlay: View
    internal lateinit var overlayTitle: TextView
    internal lateinit var overlayText: TextView
    internal lateinit var overlayPercent: TextView
    internal lateinit var overlayProgress: ProgressBar
    internal lateinit var overlaySize: TextView
    internal lateinit var overlaySpeed: TextView
    internal lateinit var overlayCurrent: TextView
    internal lateinit var overlaySteps: View
    internal lateinit var overlayStepViews: Array<TextView>
    internal lateinit var overlayButton: Button
    internal lateinit var overlayButton2: Button
    internal lateinit var distroChangeVersionButton: Button
    internal lateinit var homeUbuntuTitle: TextView

    // Toolchain
    internal lateinit var toolchainNdkStatus: TextView
    internal lateinit var toolchainCmakeStatus: TextView
    internal lateinit var toolchainNdkDot: View
    internal lateinit var toolchainCmakeDot: View
    internal lateinit var toolchainNote: TextView
    internal lateinit var toolchainInstallButton: Button
    internal lateinit var toolchainCheckButton: Button
    internal lateinit var toolchainVersionsButton: Button
    internal lateinit var toolchainDeleteButton: Button
    internal var toolchainBusy = false

    companion object {
        const val EXTRA_OPEN_AGENT_CHAT = "openAgentChat"

        @JvmStatic
        fun finishSession() {
            finishSession(false)
        }

        /**
         * Tutup semua session. Dari notifikasi (goHome=true) UI juga
         * langsung balik ke Home + keyboard disembunyikan, bukan
         * tertinggal di Terminal kosong.
         */
        @JvmStatic
        fun finishSession(goHome: Boolean) {
            // Salin dulu: callback onSessionFinished bisa masuk
            // reentrant dan mengubah sessions saat iterasi.
            for (e in ArrayList(sessions)) {
                suppressFinish.add(e.session)
                e.session.finishIfRunning()
            }
            sessions.clear()
            activeIndex = -1
            if (goHome && currentActivity != null) {
                val activity = currentActivity!!.get()
                if (activity != null) {
                    activity.postUiAlive {
                        // Stop dari notifikasi menghentikan semuanya,
                        // termasuk proses agent yang lagi jalan.
                        activity.agentsController?.stopForDistroChange()
                        activity.closeDrawer()
                        activity.hideKeyboard()
                        activity.showScreen(SCREEN_HOME)
                        activity.rebuildSessionList()
                        activity.refreshStatus()
                    }
                }
            }
        }
    }

    /**
     * Jalankan blok di UI thread hanya bila activity masih hidup.
     * Callback async (install/check/delete) yang selesai setelah
     * activity recreate/finish tidak boleh menyentuh view lama,
     * apalagi menampilkan dialog/sheet (BadTokenException) atau
     * menahan activity lama lewat antrean main looper.
     */
    internal fun postUiAlive(block: () -> Unit) {
        if (isFinishing || isDestroyed) return
        runOnUiThread {
            if (!isFinishing && !isDestroyed) block()
        }
    }

    internal fun activeEntry(): Entry? {
        if (activeIndex < 0 || activeIndex >= sessions.size) return null
        return sessions[activeIndex]
    }

    internal fun activeSession(): TerminalSession? {
        return activeEntry()?.session
    }

    internal fun runningCount(): Int {
        var n = 0
        for (e in sessions) if (e.session.isRunning) n++
        return n
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        currentActivity = WeakReference(this)
        prefs = getSharedPreferences("terminal", MODE_PRIVATE)
        if (!prefs.contains("cursorStyleBarV1")) {
            prefs.edit()
                .putInt("cursorStyle", TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR)
                .putBoolean("cursorStyleBarV1", true)
                .apply()
        }
        setContentView(R.layout.activity_main)

        bindViews()
        applyFonts(findViewById(android.R.id.content))
        setupNavigation()
        setupKeyboardWatcher()
        setupHome()
        setupDistro()
        setupTerminal()
        setupSettings()
        setupToolchain()
        agentsController = AgentsController(this)
        agentsController!!.bind()
        applyKeepScreenOn()

        for (e in sessions) e.session.updateTerminalSessionClient(this)
        if (activeSession() != null) terminalView.attachSession(activeSession())
        showScreen(SCREEN_HOME)
        refreshStatus()
        // Tap notifikasi agent: balik langsung ke chat yang masih
        // hidup di state statis, bukan session baru.
        openAgentChatFromIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        openAgentChatFromIntent(intent)
    }

    private fun openAgentChatFromIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_AGENT_CHAT, false) != true) return
        val controller = agentsController ?: return
        if (AgentsController.activeAgent == null) return
        showAgentsScreen(true)
        controller.onShowChat()
    }

    override fun onResume() {
        super.onResume()
        currentActivity = WeakReference(this)
        refreshStatus()
        agentsController?.onResumeAgents()
        startUptimeTicker()
        if (currentScreen == SCREEN_TERMINAL) terminalView.onScreenUpdated()
    }

    override fun onPause() {
        // Uptime Home tidak perlu ticking saat app di background.
        stopUptimeTicker()
        super.onPause()
    }

    override fun onDestroy() {
        stopUptimeTicker()
        // Hanya token milik section ini; callback agents yang
        // terjadwal (mis. tulis perintah login) jangan ikut hilang.
        uiHandler.removeCallbacksAndMessages("snackbar")
        uiHandler.removeCallbacksAndMessages("fontSize")
        uiHandler.removeCallbacksAndMessages("busyRecheck")
        // Flush ukuran font terakhir yang masih menunggu debounce.
        if (::prefs.isInitialized && fontSizePx > 0) {
            prefs.edit().putInt("fontSizePx", fontSizePx).apply()
        }
        navMarginAnimator?.cancel()
        navMarginAnimator = null
        if (::drawer.isInitialized) drawer.animate().cancel()
        if (::drawerScrim.isInitialized) drawerScrim.animate().cancel()
        if (::bottomNav.isInitialized) bottomNav.animate().cancel()
        if (::snackbarText.isInitialized) snackbarText.animate().cancel()
        if (::overlay.isInitialized) overlay.animate().cancel()
        // Sheet install toolchain yang masih tampil harus ikut mati
        // bersama activity, bukan jadi window leak. Install-nya
        // sendiri tetap jalan; activity baru membaca busy global.
        try {
            activeToolchainSheet?.dismiss()
        } catch (ignored: Exception) {
        }
        activeToolchainSheet = null
        statusExecutor.shutdownNow()
        // Install/delete yang sedang jalan di executor dibiarkan
        // selesai (jangan interrupt di tengah swap); callback-nya
        // dibuang postUiAlive karena activity ini sudah mati.
        executor.shutdown()
        if (currentActivity?.get() == this) currentActivity = null
        super.onDestroy()
    }

    override fun onBackPressed() {
        if (::overlay.isInitialized && overlay.visibility == View.VISIBLE) {
            // Overlay install/delete: Back tidak boleh meninggalkan
            // operasi berjalan di belakang layar kosong / finish
            // activity. Batal hanya lewat tombol Cancel install.
            if (installing || deletingDistro) {
                showSnackbar("Please wait — use Cancel install to stop")
            } else {
                // Overlay error/info: Back menutup overlay dulu.
                hideOverlay()
            }
        } else if (currentScreen == SCREEN_AGENTS && agentsController != null
            && agentsController!!.isChatVisible()
        ) {
            agentsController!!.backToList()
        } else if (currentScreen == SCREEN_TERMINAL
            && drawer.visibility == View.VISIBLE
        ) {
            closeDrawer()
        } else if (currentScreen != SCREEN_HOME) {
            showScreen(SCREEN_HOME)
        } else {
            super.onBackPressed()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == AgentsController.REQUEST_ATTACH
            && resultCode == RESULT_OK && data != null
            && agentsController != null
        ) {
            agentsController!!.onAttachmentPicked(data.data)
        }
        if (requestCode == AgentsController.REQUEST_SPEECH
            && resultCode == RESULT_OK && data != null
            && agentsController != null
        ) {
            val spoken = data.getStringArrayListExtra(
                android.speech.RecognizerIntent.EXTRA_RESULTS
            )?.firstOrNull()
            agentsController!!.onVoiceResult(spoken)
        }
    }

    // ---------- binding & navigasi ----------

    /** Dipanggil AgentsController: tampilkan layar Agents (list/chat). */
    fun showAgentsScreen(chat: Boolean) {
        currentScreen = SCREEN_AGENTS
        screenHome.visibility = View.GONE
        screenTerminal.visibility = View.GONE
        if (terminalView.hasFocus()) terminalView.clearFocus()
        screenSettings.visibility = View.GONE
        val target = if (chat) screenAgentChat else screenAgents
        val other = if (chat) screenAgents else screenAgentChat
        other.visibility = View.GONE
        if (target.visibility != View.VISIBLE) {
            // Fade murah; ViewPropertyAnimator mengikuti animator
            // duration scale sistem (0 = langsung tampil).
            target.alpha = 0f
            target.visibility = View.VISIBLE
            target.animate().alpha(1f).setDuration(160).start()
        }
        val muted = getColor(R.color.text_muted)
        for (i in navItems.indices) {
            val selected = i == SCREEN_AGENTS
            navPills[i]!!.setBackgroundResource(
                if (selected) R.drawable.bg_nav_selected else 0
            )
            val color = if (selected) Color.WHITE else muted
            navIcons[i]?.setTextColor(color)
            navLabels[i]!!.setTextColor(color)
            navLabels[i]!!.visibility = if (selected) View.VISIBLE else View.GONE
        }
        tintNavAgentsIcon(true)
        navSettingsIcon?.setColorFilter(muted)
        updateBottomNavVisibility()
    }

    // Override: tidak bisa jadi extension, jadi tetap member di sini;
    // helper drawer-nya (drawerWidthPx/setDrawerOffset/closeDrawer)
    // adalah extension section drawer.
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (currentScreen != SCREEN_TERMINAL) {
            drawerDragging = false
            drawerEdgeTouch = false
            return super.dispatchTouchEvent(event)
        }
        val density = resources.displayMetrics.density
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                drawerDownX = event.x
                drawerDownY = event.y
                drawerDragging = false
                drawerEdgeTouch = drawer.visibility != View.VISIBLE
                    && event.x < 28 * density
                drawerStartX = if (drawer.visibility == View.VISIBLE)
                    drawer.translationX else -drawerWidthPx().toFloat()
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - drawerDownX
                val dy = event.y - drawerDownY
                if (!drawerDragging
                    && Math.abs(dx) > 12 * density
                    && Math.abs(dx) > Math.abs(dy) * 1.4f
                    && (drawerEdgeTouch
                        || drawer.visibility == View.VISIBLE)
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
                    super.dispatchTouchEvent(cancel)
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
                        // withEndAction(null): end-action closeDrawer
                        // sebelumnya tidak boleh menyembunyikan drawer
                        // yang baru dibuka lagi ini.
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
            else -> {
            }
        }
        return super.dispatchTouchEvent(event)
    }

    // ---------- TerminalSessionClient ----------

    override fun onTextChanged(changedSession: TerminalSession) {
        if (changedSession == activeSession()) terminalView.onScreenUpdated()
    }

    override fun onTitleChanged(changedSession: TerminalSession) {
        // Nama session dikelola user lewat drawer, judul shell tidak
        // menimpanya. Judul bisa berubah sangat sering (OSC dari
        // program yang jalan): update teks subtitle di tempat,
        // jangan rebuild seluruh daftar session tiap perubahan.
        updateSessionTitles()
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
            if (activeIndex >= sessions.size) activeIndex = sessions.size - 1
        }
        if (sessions.isEmpty()) {
            TerminalService.stop(this)
        }
        if (activeSession() != null) {
            terminalView.attachSession(activeSession())
        }
        rebuildSessionList()
        refreshStatus()
        if (suppressed) return
        // Exit bersih tanpa overlay/snackbar yang mengganggu:
        // masih ada session lain -> langsung pindah ke session itu
        // (mis. exit di Session 2, pindah ke Session 1);
        // session terakhir -> keyboard disembunyikan, balik Home.
        hideOverlay()
        if (sessions.isEmpty()) {
            hideKeyboard()
            if (currentScreen == SCREEN_TERMINAL) showScreen(SCREEN_HOME)
        } else {
            hideKeyboard()
            if (currentScreen == SCREEN_TERMINAL) {
                terminalView.onScreenUpdated()
            }
        }
    }

    override fun onCopyTextToClipboard(s: TerminalSession, text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE)
            as? ClipboardManager
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("terminal", text))
            showSnackbar("Copied to clipboard")
        }
    }

    override fun onPasteTextFromClipboard(s: TerminalSession?) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE)
            as? ClipboardManager
        if (clipboard != null && clipboard.hasPrimaryClip()
            && clipboard.primaryClip!!.itemCount > 0
        ) {
            val text = clipboard.primaryClip!!.getItemAt(0)
                .coerceToText(this)
            val active = activeSession()
            if (text != null && active != null) active.write(text.toString())
        }
    }

    override fun onBell(s: TerminalSession) {
        if (!prefs.getBoolean("bellVibrate", false)) return
        // Bell bisa bunyi beruntun; jangan lookup service tiap kali.
        val vibrator = vibratorCache
            ?: (getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)
                ?.also { vibratorCache = it }
            ?: return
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

    override fun onColorsChanged(s: TerminalSession) {
        terminalView.onScreenUpdated()
    }

    override fun onTerminalCursorStateChange(state: Boolean) {
        terminalView.setTerminalCursorBlinkerState(false, true)
    }

    override fun setTerminalShellPid(s: TerminalSession, pid: Int) {
        Log.i(TAG, "proot pid=" + pid)
    }

    override fun getTerminalCursorStyle(): Int? {
        return prefs.getInt(
            "cursorStyle",
            TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR
        )
    }

    // ---------- TerminalViewClient ----------

    override fun onScale(scale: Float): Float {
        val density = resources.displayMetrics.density
        val min = (8 * density).toInt()
        val max = (32 * density).toInt()
        val newSize = Math.max(
            min, Math.min(max, Math.round(fontSizePx * scale))
        )
        if (newSize != fontSizePx) {
            fontSizePx = newSize
            terminalView.setTextSize(fontSizePx)
            // Pinch memanggil onScale beruntun: tulis prefs sekali
            // setelah gerakan berhenti, bukan tiap langkah.
            uiHandler.removeCallbacksAndMessages("fontSize")
            uiHandler.postDelayed({
                prefs.edit().putInt("fontSizePx", fontSizePx).apply()
            }, "fontSize", 300)
        }
        return 1.0f
    }

    override fun onSingleTapUp(e: MotionEvent) {
        terminalView.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE)
            as? InputMethodManager
        imm?.showSoftInput(terminalView, 0)
    }

    override fun shouldBackButtonBeMappedToEscape(): Boolean = false
    override fun shouldEnforceCharBasedInput(): Boolean = true
    override fun shouldUseCtrlSpaceWorkaround(): Boolean = false
    override fun isTerminalViewSelected(): Boolean = true
    override fun copyModeChanged(copyMode: Boolean) {}

    override fun onKeyDown(keyCode: Int, e: KeyEvent, s: TerminalSession): Boolean {
        return false
    }

    override fun onKeyUp(keyCode: Int, e: KeyEvent): Boolean {
        return false
    }

    override fun onLongPress(event: MotionEvent): Boolean {
        return false
    }

    override fun readControlKey(): Boolean = ctrlDown
    override fun readAltKey(): Boolean = altDown
    override fun readShiftKey(): Boolean = false
    override fun readFnKey(): Boolean = false

    override fun onCodePoint(
        codePoint: Int, ctrlDownFromEvent: Boolean,
        s: TerminalSession
    ): Boolean {
        if (ctrlDown || altDown) {
            ctrlDown = false
            altDown = false
            updateToggleColors()
        }
        return false
    }

    override fun onEmulatorSet() {
        val active = activeSession()
        if (active != null && active.emulator != null) {
            val colors = active.emulator!!.mColors.mCurrentColors
            colors[TextStyle.COLOR_INDEX_FOREGROUND] = 0xFFF2F4FA.toInt()
            colors[TextStyle.COLOR_INDEX_BACKGROUND] = 0xFF000000.toInt()
            colors[TextStyle.COLOR_INDEX_CURSOR] = 0xFF38E1C6.toInt()
            colors[1] = 0xFFF87171.toInt()
            colors[2] = 0xFF4ADE80.toInt()
            colors[3] = 0xFFFBBF24.toInt()
            colors[4] = 0xFF7C6CFF.toInt()
            colors[7] = 0xFFF2F4FA.toInt()
            colors[15] = 0xFFFFFFFF.toInt()
        }
        terminalView.setTerminalCursorBlinkerRate(0)
        terminalView.setTerminalCursorBlinkerState(false, true)
    }

    // ---------- logging callbacks ----------

    override fun logError(tag: String, message: String) { Log.e(tag, message) }
    override fun logWarn(tag: String, message: String) { Log.w(tag, message) }
    override fun logInfo(tag: String, message: String) { Log.i(tag, message) }
    override fun logDebug(tag: String, message: String) { Log.d(tag, message) }
    override fun logVerbose(tag: String, message: String) { Log.v(tag, message) }

    override fun logStackTraceWithMessage(
        tag: String, message: String, e: Exception
    ) {
        Log.e(tag, message, e)
    }

    override fun logStackTrace(tag: String, e: Exception) {
        Log.e(tag, "stack", e)
    }

    override fun hasLogLevelDebug(): Boolean = false
    override fun hasLogLevelVerbose(): Boolean = false
}
