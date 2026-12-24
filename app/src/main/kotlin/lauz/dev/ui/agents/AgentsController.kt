package lauz.dev.ui.agents

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.util.ArrayDeque
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import lauz.dev.R
import lauz.dev.core.json.Json
import lauz.dev.core.markdown.Markdown
import lauz.dev.data.acp.*
import lauz.dev.data.rootfs.*
import lauz.dev.ui.MainActivity
import lauz.dev.ui.common.BottomSheet
import lauz.dev.ui.font

/**
 * Layar Agents + chat ACP. Satu agent aktif dalam satu waktu
 * (RAM HP terbatas); proses dan riwayat chat disimpan statis
 * di companion supaya tetap hidup saat pindah layar / activity
 * dibuat ulang. Section lain (daftar agent, chat, sesi, ACP,
 * installer) hidup sebagai internal extension di package ini.
 */
class AgentsController(internal val activity: MainActivity) {

    internal val ui = Handler(Looper.getMainLooper())
    internal val installedPaths: MutableMap<String, String> = HashMap()
    /* Agent yang statusnya benar-benar sudah diketahui dari deteksi
       selesai. Di luar set ini statusnya "checking", bukan
       "not installed": menebak dari map kosong adalah bug race
       yang menawarkan Install untuk agent yang sudah terpasang. */
    internal val knownAgentIds: MutableSet<String> = HashSet()
    internal var detecting = false
    /* Keadaan busy/installed saat refreshDetection terakhir:
       transisi keduanya (mis. switch/delete selesai selagi
       daftar agent terlihat) harus memicu deteksi ulang,
       sedangkan resume tanpa perubahan tidak boleh spawn
       proot lagi. null = belum pernah. */
    internal var lastDetectionBusy: Boolean? = null
    internal var lastDetectionInstalled: Boolean? = null
    internal var detectionFailed = false
    internal var pendingDetectionAgent: AgentCatalog.Agent? = null
    internal var pendingDetectionAsTap = false
    internal var pendingDetectionSheet: BottomSheet? = null
    internal var detailAgent: AgentCatalog.Agent? = null
    internal var detailSheet: BottomSheet? = null
    internal var detailInstalled = false
    internal var installProcess: Process? = null
    internal var chatVisible = false
    internal var agentsScreenVisible = false
    internal var elicitationSheet: BottomSheet? = null
    internal var agentList: LinearLayout? = null
    internal var agentListNote: TextView? = null
    internal var chatTitle: TextView? = null
    internal var chatSubtitle: TextView? = null
    internal var chatScroll: ScrollView? = null
    internal var chatMessages: LinearLayout? = null
    internal var scrollDownPill: TextView? = null
    internal var stickToBottom = true
    internal var forceScrollBottom = false
    internal var lastLoginOpenAt = 0L
    internal var renderScheduled = false
    internal var lastRenderAt = 0L
    internal val entryViewCache = IdentityHashMap<Entry, CachedEntryView>()
    internal val expandedDetails: MutableSet<String> = HashSet()
    internal val markdownCache: java.util.LinkedHashMap<String, List<Markdown.Block>> =
        object : java.util.LinkedHashMap<String, List<Markdown.Block>>(32, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, List<Markdown.Block>>
            ): Boolean = size > 32
        }
    internal var cachedEmptyView: View? = null
    internal var cachedEmptySig = ""
    internal var loadEarlierButton: TextView? = null
    internal var cachedPermission: Permission? = null
    internal var cachedPermissionView: View? = null
    internal var windowStart = 0
    internal var windowPinned = false
    internal var lastEntryCount = 0
    internal var preserveScrollDelta = false
    internal var thoughtUpdateScheduled = false
    internal var chatStatus: TextView? = null
    internal var contextBar: View? = null
    internal var contextLabel: TextView? = null
    internal var contextPercent: TextView? = null
    internal var contextProgress: ProgressBar? = null
    internal var slashSuggestions: LinearLayout? = null
    internal var slashScroll: ScrollView? = null
    internal var composer: EditText? = null
    internal var modeButton: TextView? = null
    internal var modelButton: View? = null
    internal var modelLabel: TextView? = null
    internal var modelIcon: ImageView? = null
    internal var thinkButton: TextView? = null
    internal var chatIcon: ImageView? = null
    internal var sendButton: TextView? = null
    internal var composerBox: View? = null
    internal var composerBar: View? = null
    internal var composerBg: GradientDrawable? = null
    internal var attachButton: TextView? = null
    internal var attachExpanded: TextView? = null
    internal var micButton: ImageView? = null
    internal var micExpanded: ImageView? = null
    internal var sendExpanded: TextView? = null
    internal var attachmentChip: TextView? = null
    internal var composerExpanded = false
    internal var speechAvailable = false

    internal var attachmentName: String? = null
    internal var attachmentMime: String? = null
    internal var attachmentBase64: String? = null
    internal var attachmentText: String? = null
    fun bind() {
        agentList = activity.findViewById(R.id.agentList)
        agentListNote = activity.findViewById(R.id.agentListNote)
        chatTitle = activity.findViewById(R.id.agentChatTitle)
        chatSubtitle = activity.findViewById(R.id.agentChatSubtitle)
        chatScroll = activity.findViewById(R.id.agentChatScroll)
        chatMessages = activity.findViewById(R.id.agentChatMessages)
        scrollDownPill = activity.findViewById(R.id.agentScrollDown)
        chatScroll!!.setOnScrollChangeListener { _, _, _, _, _ ->
            stickToBottom = isNearChatBottom()
            if (stickToBottom) scrollDownPill?.visibility = View.GONE
        }
        scrollDownPill!!.setOnClickListener { scrollChatToBottom(true) }
        /* Keyboard naik / status working muncul: viewport chat
           menyusut tapi scrollY diam, jadi bubble terakhir jatuh
           ke bawah lipatan. Bila user menempel di bawah, kejar
           akhir; bila lagi baca jauh di atas, jangan paksa. */
        chatScroll!!.addOnLayoutChangeListener {
                _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            val height = bottom - top
            val oldHeight = oldBottom - oldTop
            val shrank = oldHeight > 0 && height < oldHeight
            if (shrank && chatVisible && stickToBottom) {
                scrollChatToBottom(false)
            }
        }
        chatStatus = activity.findViewById(R.id.agentChatStatus)
        contextBar = activity.findViewById(R.id.agentContextBar)
        contextLabel = activity.findViewById(R.id.agentContextLabel)
        contextPercent = activity.findViewById(R.id.agentContextPercent)
        contextProgress = activity.findViewById(R.id.agentContextProgress)
        slashSuggestions = activity.findViewById(R.id.agentSlashSuggestions)
        slashScroll = activity.findViewById(R.id.agentSlashScroll)
        composer = activity.findViewById(R.id.agentComposer)
        modeButton = activity.findViewById(R.id.agentModeButton)
        modelButton = activity.findViewById(R.id.agentModelButton)
        modelLabel = activity.findViewById(R.id.agentModelLabel)
        modelIcon = activity.findViewById(R.id.agentModelIcon)
        thinkButton = activity.findViewById(R.id.agentThinkButton)
        chatIcon = activity.findViewById(R.id.agentChatIcon)
        sendButton = activity.findViewById(R.id.agentSend)
        composerFocusScroll()
        activity.findViewById<View>(R.id.agentChatBack)
            .setOnClickListener { backToList() }
        activity.findViewById<View>(R.id.agentChatMenu)
            .setOnClickListener { showChatMenu() }
        chatTitle!!.setOnClickListener { showSessions() }
        chatSubtitle!!.setOnClickListener { showSessions() }
        chatIcon!!.setOnClickListener { showSessions() }
        sendButton!!.setOnClickListener {
            if (busy) cancelPrompt() else sendPrompt()
        }
        modeButton!!.setOnClickListener { showModePicker() }
        modelButton!!.setOnClickListener { showModelPicker() }
        thinkButton!!.setOnClickListener { showThinkPicker() }
        activity.findViewById<View>(R.id.agentAddCustom)
            .setOnClickListener { showCustomAgentDialog() }
        composer!!.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                updateSlashSuggestions()
                refreshComposerSend()
                val value = s?.toString() ?: ""
                if (value.contains('\n') || value.length > 60) {
                    setComposerExpanded(true)
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        bindComposerBox()
        renderAgentList()
        renderChat()
    }

    /** Tap message box: keyboard akan naik dan viewport menyusut;
     *  layout listener di bind() yang mengejar akhir. */
    internal fun composerFocusScroll() {
        val composer = composer ?: return
        composer.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) setComposerExpanded(true)
            if (hasFocus && chatVisible && stickToBottom) {
                chatScroll?.postDelayed({
                    if (chatVisible && stickToBottom) {
                        scrollChatToBottom(false)
                    }
                }, 280)
            }
        }
    }

    fun isChatVisible(): Boolean = chatVisible

    fun onShowAgents() {
        agentsScreenVisible = true
        chatVisible = false
        refreshDetection()
        maybeShowBackFromLogin()
    }

    /** Kembali ke tab Agents saat chat masih terbuka (habis login). */
    fun onShowChat() {
        agentsScreenVisible = true
        chatVisible = true
        forceScrollBottom = true
        renderChat()
        refreshSelectorButtons()
        maybeShowBackFromLogin()
    }

    /**
     * Resume selagi daftar agent terlihat: render ulang selalu
     * (pill busy/running bisa berubah di background), tapi
     * deteksi proot hanya bila busy/installed berubah sejak
     * deteksi terakhir atau masih ada agent yang belum
     * diketahui statusnya.
     */
    fun onResumeAgents() {
        if (!agentsScreenVisible || chatVisible) return
        val busy = RootfsInstaller.isBusy()
        val installed = RootfsInstaller
            .isInstalled(activity)
        val unknown = installed && !busy && !detecting &&
            AgentCatalog.all(activity).any {
                !knownAgentIds.contains(it.id)
            }
        if (busy != lastDetectionBusy ||
                installed != lastDetectionInstalled || unknown) {
            refreshDetection()
        } else {
            renderAgentList()
        }
    }

    /**
     * Dipanggil dari jalur status Home/Distro (termasuk
     * busyRecheck): hanya bereaksi pada transisi busy/installed
     * selagi daftar agent terlihat, selain itu diam.
     */
    fun onAgentListStateMaybeChanged() {
        if (!agentsScreenVisible || chatVisible) return
        val busy = RootfsInstaller.isBusy()
        val installed = RootfsInstaller
            .isInstalled(activity)
        if (busy != lastDetectionBusy ||
                installed != lastDetectionInstalled) {
            refreshDetection()
        }
    }

    fun onHideAgents() {
        agentsScreenVisible = false
    }

    fun backToList() {
        discardEmptyNewSession()
        chatVisible = false
        activity.showAgentsScreen(false)
        refreshDetection()
    }

    internal fun dp(value: Float): Int =
        (value * activity.resources.displayMetrics.density).roundToInt()

    internal fun dp(value: Int): Int = dp(value.toFloat())

    internal fun text(
        value: String, size: Float, color: Int, fontTag: String
    ): TextView {
        val view = TextView(activity)
        view.text = value
        view.textSize = size
        view.setTextColor(color)
        view.typeface = activity.font(fontTag)
        return view
    }

    internal fun text(value: String, size: Int, color: Int, fontTag: String): TextView =
        text(value, size.toFloat(), color, fontTag)
    internal fun color(resId: Int): Int = activity.getColor(resId)

    /** Teks chat bisa diseleksi long-press, tapi tidak boleh
     *  mengambil fokus: setTextIsSelectable(true) membuat
     *  TextView focusable+focusableInTouchMode, jadi tap/hold
     *  di isi chat mencuri fokus+kursor composer dan ketikan
     *  berikutnya hilang ke TextView non-editable. Seleksi
     *  long-press tetap jalan tanpa fokus. */
    internal fun TextView.selectableNoFocus() {
        setTextIsSelectable(true)
        isFocusable = false
        isFocusableInTouchMode = false
    }

    internal fun glass(fill: Int, stroke: Int, radiusDp: Float): GradientDrawable =
        roundedBg(fill, stroke, radiusDp)

    internal fun glass(fill: Int, stroke: Int, radiusDp: Int): GradientDrawable =
        glass(fill, stroke, radiusDp.toFloat())
    internal fun glassRipple(selected: Boolean): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(0x26FFFFFF),
            glass(if (selected) GLASS_SELECTED else GLASS,
                if (selected) 0x667C6CFF else GLASS_BORDER, 16f),
            glass(-1, 0, 16f))

    internal fun glassPill(on: Boolean): GradientDrawable =
        glass(if (on) 0xCC0B1F1C.toInt() else GLASS_DEEP,
            if (on) 0x6638E1C6 else GLASS_BORDER, 20f)

    internal fun iconView(resId: Int, tint: Int, sizeDp: Int): ImageView {
        val icon = ImageView(activity)
        icon.setImageResource(resId)
        icon.setColorFilter(tint)
        icon.scaleType = ImageView.ScaleType.FIT_CENTER
        icon.layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        return icon
    }

    internal fun setSearchIcon(field: EditText) {
        val icon = activity.getDrawable(R.drawable.ic_search) ?: return
        icon.setTint(color(R.color.text_muted))
        val size = dp(18)
        icon.setBounds(0, 0, size, size)
        field.setCompoundDrawables(icon, null, null, null)
        field.compoundDrawablePadding = dp(8)
    }
    internal class Entry(internal var kind: String) {
        internal var text = ""
        internal var title = ""
        internal var status = ""
        internal var detail = ""
        internal var toolId = ""
        /* Kartu file (tool yang mengubah file). */
        internal var filePath = ""
        internal var fileOldText: String? = null
        internal var fileNewText = ""
        internal var fileCreated = false
        internal var hasDiff = false
        internal var expanded = false
        /* Thought streaming: chunk ditampung StringBuilder, bukan
           text += chunk (menyalin ulang seluruh isi tiap chunk). */
        internal var stream: StringBuilder? = null
        internal var streamStartedAt = 0L
        internal var streamEndedAt = 0L
        internal var showAllThought = false
    }
    internal class Permission {
        internal var params: Map<String, Any?>? = null
        internal var options: List<Any?>? = null
        internal val latch = CountDownLatch(1)
        internal var chosenOptionId: String? = null
        internal var cancelled = false
        internal var resolved = false
    }
    internal class Elicitation {
        internal val latch = CountDownLatch(1)
        internal var params: Map<String, Any?>? = null
        internal var result: Map<String, Any?>? = null
        internal var resolved = false
        internal var sheet: BottomSheet? = null
    }
    internal class GuestTerminal {
        internal var process: Process? = null
        internal val output = StringBuilder()
        @Volatile internal var exitCode: Int? = null
        internal var truncated = false
        internal var limit = 1024 * 1024
    }
    internal class CachedEntryView {
        internal var view: View? = null
        internal var signature: String? = null
        internal var thought: ThoughtHolder? = null
    }
    internal class ThoughtHolder {
        internal var label: TextView? = null
        internal var chevron: TextView? = null
        internal var body: LinearLayout? = null
        internal var plain: TextView? = null
        internal var markdownRendered = false
        internal var plainRenderedLen = -1
    }

    companion object {
        internal const val TAG = "ATerminal"
        /* ATerminal v8.6: compact AMOLED glass. Nilai desimal
           bertanda dari hex ARGB aslinya supaya const val Int. */
        internal const val GLASS = -871757297 /* 0xCC0A0A0F */
        internal const val GLASS_DEEP = -1290661352 /* 0xB3121218 */
        internal const val GLASS_SELECTED = -870902741 /* 0xCC17142B */
        internal const val GLASS_BORDER = 0x26FFFFFF
        internal const val GLASS_BORDER_BRIGHT = 0x33FFFFFF
        internal const val ACCENT = -8622849 /* 0xFF7C6CFF */
        internal const val TEAL = -13049402 /* 0xFF38E1C6 */
        const val REQUEST_ATTACH = 41
        const val REQUEST_SPEECH = 42

        internal var agentProcess: Process? = null
        internal var client: AcpClient? = null
        @Volatile internal var agentGeneration = 0
        internal var activeAgent: AgentCatalog.Agent? = null
        internal var sessionId: String? = null
        internal var lastSessionId: String? = null
        internal var lastSessionCwd = "/root"
        internal var pendingPrompt: String? = null
        internal var pendingAttachmentName: String? = null
        internal var pendingAttachmentMime: String? = null
        internal var pendingAttachmentBase64: String? = null
        internal var pendingAttachmentText: String? = null
        /* Balik dari login terminal: flag agent yang login-nya
           dibuka, dikonsumsi sekali saat user kembali. */
        internal var pendingLoginAgentId: String? = null
        /* Prompt yang gagal karena auth / masih antre saat login
           dibuka, ditawarkan kirim ulang di sheet Back from login. */
        internal var loginRetryAgentId: String? = null
        internal var loginRetryPrompt: String? = null
        internal var loginRetryAttachmentName: String? = null
        internal var loginRetryAttachmentMime: String? = null
        internal var loginRetryAttachmentBase64: String? = null
        internal var loginRetryAttachmentText: String? = null
        internal var sessionTitle = ""
        internal var cwd = "/root"
        internal var busy = false
        internal var replayingSession = false
        internal var replaySessionId: String? = null
        internal var starting = false
        internal var browseAfterInit = false
        /* Session baru auto-start tapi belum ada prompt: jangan
           jadi lastSession, hapus saat ditinggalkan. */
        internal var emptyNewSession = false
        internal var entriesSessionId: String? = null
        internal var loadingSession = false
        internal var browseReadyCallback: Runnable? = null
        internal var agentCapabilities: Map<String, Any?>? = null
        internal var authMethods: List<Any?>? = null
        internal var modes: Map<String, Any?>? = null
        internal var models: Map<String, Any?>? = null
        internal var configOptions: List<Any?>? = null
        internal var availableCommands: List<Any?>? = null
        internal val entries: MutableList<Entry> = ArrayList()
        internal val toolEntries: MutableMap<String, Entry> = HashMap()
        internal var stderrTail = ""
        internal var pendingPermission: Permission? = null
        internal val permissionQueue = ArrayDeque<Permission>()
        internal var pendingElicitation: Elicitation? = null
        internal val elicitationQueue = ArrayDeque<Elicitation>()
        internal val guestTerminals = ConcurrentHashMap<String, GuestTerminal>()
        internal val terminalCounter = AtomicInteger()
        /* Cache versi per agent selama app hidup; "" = sudah
           dicek, tidak diketahui. */
        internal val installedVersions: MutableMap<String, String> = HashMap()
        internal val latestVersions: MutableMap<String, String> = HashMap()
        internal val versionChecking: MutableSet<String> = HashSet()
        internal val versionCallbacks: MutableMap<String, MutableList<Runnable>> =
            HashMap()
        internal var contextUsed = -1L
        internal var contextSize = -1L
        internal var contextCost = ""
        /* Compaction berjalan: bar context indeterminate +
           status jelas. Setelah selesai agent sering tidak
           mengirim usage_update baru sampai prompt berikut,
           jadi contextUsed jadi estimasi (summary + keep)
           sampai usage asli berikutnya datang. */
        internal var compactionActive = false
        internal var contextEstimated = false
        internal var contextBeforeCompaction = -1L
    }
}
