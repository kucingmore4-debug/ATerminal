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

/** Sheet sekali per kepulangan dari login terminal. Flag
 *  dikonsumsi sebelum sheet tampil, jadi pindah tab biasa
 *  sesudahnya tidak memunculkannya lagi. Tidak ada restart
 *  otomatis: user yang memilih. */
internal fun AgentsController.maybeShowBackFromLogin() {
    val agentId = AgentsController.pendingLoginAgentId ?: return
    /* Sudah balik dari terminal: login berikutnya sah dibuka
       lagi walau kepulangan ini <3 detik sejak login dibuka. */
    lastLoginOpenAt = 0
    AgentsController.pendingLoginAgentId = null
    val agent = AgentCatalog.all(activity)
        .firstOrNull { it.id == agentId } ?: return
    ui.postDelayed({
        if (agentsScreenVisible) {
            showBackFromLoginSheet(agent)
        } else if (AgentsController.pendingLoginAgentId == null) {
            /* Keburu pindah tab lagi: simpan buat kepulangan
               berikutnya, jangan hilang. */
            AgentsController.pendingLoginAgentId = agentId
        }
    }, 350)
}

internal fun AgentsController.stashLoginRetry(
    agent: AgentCatalog.Agent?, prompt: String?,
    name: String?, mime: String?, base64: String?, attachText: String?
) {
    if (agent == null || prompt.isNullOrEmpty()) return
    AgentsController.loginRetryAgentId = agent.id
    AgentsController.loginRetryPrompt = prompt
    AgentsController.loginRetryAttachmentName = name
    AgentsController.loginRetryAttachmentMime = mime
    AgentsController.loginRetryAttachmentBase64 = base64
    AgentsController.loginRetryAttachmentText = attachText
}

internal fun AgentsController.clearLoginRetryFor(agentId: String?) {
    if (agentId != null && agentId == AgentsController.loginRetryAgentId) {
        clearLoginRetry()
    }
}

internal fun AgentsController.clearLoginRetry() {
    AgentsController.loginRetryAgentId = null
    AgentsController.loginRetryPrompt = null
    AgentsController.loginRetryAttachmentName = null
    AgentsController.loginRetryAttachmentMime = null
    AgentsController.loginRetryAttachmentBase64 = null
    AgentsController.loginRetryAttachmentText = null
}

internal fun AgentsController.showBackFromLoginSheet(agent: AgentCatalog.Agent) {
    val hasRetry = agent.id == AgentsController.loginRetryAgentId
        && !AgentsController.loginRetryPrompt.isNullOrEmpty()
    val retryPrompt = if (hasRetry) AgentsController.loginRetryPrompt else null
    val retryName = if (hasRetry) AgentsController.loginRetryAttachmentName else null
    val retryMime = if (hasRetry) AgentsController.loginRetryAttachmentMime else null
    val retryBase64 = if (hasRetry) AgentsController.loginRetryAttachmentBase64 else null
    val retryText = if (hasRetry) AgentsController.loginRetryAttachmentText else null
    val storedId = agentPrefs().getString("lastSessionId:" + agent.id, "")
    val hasLast = !storedId.isNullOrEmpty()
    val storedTitle = agentPrefs().getString("lastSessionTitle:" + agent.id, "")
    val storedCwd = agentPrefs().getString("lastSessionCwd:" + agent.id, "/root")

    val sheet = BottomSheet(activity, 0.62f)
    var handled = false
    /* Dismiss lewat scrim/back/drag = sama seperti "Not yet":
       prompt + lampiran jangan hilang / nyangkut jadi stash
       basi yang muncul lagi di login berikutnya. */
    sheet.setOnDismiss {
        if (!handled) {
            clearLoginRetryFor(agent.id)
            if (hasRetry) restoreRetryToComposer(
                retryPrompt, retryName, retryMime, retryBase64, retryText)
        }
    }
    val box = sheet.scrollContent(16)
    val head = LinearLayout(activity)
    head.orientation = LinearLayout.HORIZONTAL
    head.gravity = Gravity.CENTER_VERTICAL
    head.addView(agentIconView(agent, 44))
    val headTexts = LinearLayout(activity)
    headTexts.orientation = LinearLayout.VERTICAL
    val headParams = LinearLayout.LayoutParams(
        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    headParams.leftMargin = dp(10)
    headTexts.addView(text("Back from login", 18f,
        color(R.color.text_primary), "sansm"))
    headTexts.addView(text(agent.name, 13f,
        color(R.color.text_muted), "sans"))
    head.addView(headTexts, headParams)
    box.addView(head)
    val body = text("Finished logging in? Restart " + agent.name +
        " so the new login is picked up. Nothing restarts " +
        "until you pick.", 14f, color(R.color.text_muted), "sans")
    body.setLineSpacing(0f, 1.35f)
    body.setPadding(0, dp(10), 0, dp(2))
    box.addView(body)
    val preview = if (hasRetry) {
        "“" + retryPrompt!!.replace('\n', ' ') + "”"
    } else ""
    addChoiceRow(box, "↻",
        if (hasRetry) "Restart agent, new session & resend"
        else "Restart agent & new session",
        if (hasRetry) "Fresh session, then resend " + preview
        else "Fresh session; pick a model before sending",
        true) {
        handled = true
        sheet.dismiss()
        clearLoginRetryFor(agent.id)
        restartAfterLogin(agent, retryPrompt, retryName,
            retryMime, retryBase64, retryText)
    }
    if (hasLast) {
        val label = if (storedTitle.isNullOrEmpty()) {
            "your previous session"
        } else storedTitle
        addChoiceRow(box, "▶",
            if (hasRetry) "Retry last session & resend"
            else "Retry last session",
            "Resume " + label + " · " + storedCwd +
                " with the new login",
            false) {
            handled = true
            sheet.dismiss()
            clearLoginRetryFor(agent.id)
            retryLastAfterLogin(agent, retryPrompt, retryName,
                retryMime, retryBase64, retryText)
        }
    }
    val notYet: Button = secondaryButton("Not yet")
    notYet.setOnClickListener {
        handled = true
        sheet.dismiss()
        clearLoginRetryFor(agent.id)
        if (hasRetry) restoreRetryToComposer(
            retryPrompt, retryName, retryMime, retryBase64, retryText)
    }
    box.addView(notYet, buttonParams(dp(10)))
    sheet.show()
}

/** "Not yet"/dismiss sheet: prompt gagal kembali ke composer
 *  beserta lampirannya, walau composer sudah terisi (ditambah
 *  di bawah, tidak ditimpa) atau login dibuka dari daftar
 *  agent. Lampiran hanya dipulihkan bila belum ada lampiran
 *  lain terpasang. */
internal fun AgentsController.restoreRetryToComposer(
    prompt: String?, name: String?, mime: String?,
    base64: String?, attachText: String?
) {
    if (prompt.isNullOrEmpty()) return
    val composer = composer ?: return
    val current = composer.text.toString()
    if (current.trim().isEmpty()) {
        composer.setText(prompt)
    } else if (current.trim() != prompt) {
        composer.setText(current + "\n" + prompt)
    }
    composer.setSelection(composer.text.length)
    if (base64 != null && attachmentBase64 == null) {
        attachmentName = name
        attachmentMime = mime
        attachmentBase64 = base64
        attachmentText = attachText
        setStatus("Attachment " + name + " ready to send")
    }
}

internal fun AgentsController.queueRetryPrompt(
    prompt: String?, name: String?, mime: String?,
    base64: String?, attachText: String?
) {
    if (prompt.isNullOrEmpty()) return
    AgentsController.pendingPrompt = prompt
    AgentsController.pendingAttachmentName = name
    AgentsController.pendingAttachmentMime = mime
    AgentsController.pendingAttachmentBase64 = base64
    AgentsController.pendingAttachmentText = attachText
    updateSendButton()
}

/** Pilihan utama: proses lama dimatikan (login baru harus
 *  kebaca), session baru auto-start, prompt antre dikirim
 *  ulang begitu session siap lewat dispatchPendingPrompt. */
internal fun AgentsController.restartAfterLogin(
    agent: AgentCatalog.Agent, prompt: String?, name: String?,
    mime: String?, base64: String?, attachText: String?
) {
    val liveClient = AgentsController.client
    val sameLive = AgentsController.activeAgent?.id == agent.id
        && liveClient != null && !liveClient.isClosed()
        && AgentsController.sessionId != null
    if (!sameLive) {
        /* openChat menghentikan proses lama dan auto-start
           session baru; prompt antre dipasang sesudahnya
           karena openChat membersihkan AgentsController.pendingPrompt. */
        openChat(agent, 3)
        queueRetryPrompt(prompt, name, mime, base64, attachText)
        return
    }
    agentsScreenVisible = true
    chatVisible = true
    activity.showAgentsScreen(true)
    discardEmptyNewSession()
    stopAgentProcess()
    AgentsController.entries.clear()
    AgentsController.toolEntries.clear()
    AgentsController.entriesSessionId = null
    AgentsController.loadingSession = false
    AgentsController.sessionId = null
    AgentsController.lastSessionId = null
    AgentsController.browseAfterInit = false
    AgentsController.sessionTitle = ""
    AgentsController.contextUsed = -1
    AgentsController.contextSize = -1
    AgentsController.contextCost = ""
    AgentsController.compactionActive = false
    AgentsController.contextEstimated = false
    AgentsController.contextBeforeCompaction = -1L
    clearPendingPrompt()
    clearAttachment()
    AgentsController.modes = null
    AgentsController.models = null
    AgentsController.configOptions = null
    AgentsController.availableCommands = null
    AgentsController.emptyNewSession = true
    queueRetryPrompt(prompt, name, mime, base64, attachText)
    renderChat()
    updateSubtitle()
    updateSendButton()
    refreshSelectorButtons()
    startAgent(agent)
}

/** Retry session terakhir dengan proses segar supaya login
 *  baru kebaca; riwayat lokal dipertahankan openChat mode 1. */
internal fun AgentsController.retryLastAfterLogin(
    agent: AgentCatalog.Agent, prompt: String?, name: String?,
    mime: String?, base64: String?, attachText: String?
) {
    val liveClient = AgentsController.client
    val sameLive = AgentsController.activeAgent?.id == agent.id
        && liveClient != null && !liveClient.isClosed()
        && AgentsController.sessionId != null
    if (sameLive) {
        /* Lepas proses/session hidup supaya openChat tidak
           early-return ke proses lama yang belum login. */
        stopAgentProcess()
        AgentsController.sessionId = null
    }
    openChat(agent, 1)
    queueRetryPrompt(prompt, name, mime, base64, attachText)
}
