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

internal fun MainActivity.bindViews() {
    screenHome = findViewById(R.id.screenHome)
    screenTerminal = findViewById(R.id.screenTerminal)
    screenAgents = findViewById(R.id.screenAgents)
    screenAgentChat = findViewById(R.id.screenAgentChat)
    screenSettings = findViewById(R.id.screenSettings)

    navItems[SCREEN_HOME] = findViewById(R.id.navHome)
    navItems[SCREEN_TERMINAL] = findViewById(R.id.navTerminal)
    navItems[SCREEN_AGENTS] = findViewById(R.id.navAgents)
    navItems[SCREEN_SETTINGS] = findViewById(R.id.navSettings)
    navIcons[SCREEN_HOME] = findViewById(R.id.navHomeIcon)
    navIcons[SCREEN_TERMINAL] = findViewById(R.id.navTerminalIcon)
    navAgentsIcon = findViewById(R.id.navAgentsIcon)
    navSettingsIcon = findViewById(R.id.navSettingsIcon)
    homeUptime = findViewById(R.id.homeUptime)
    homeSessionSub = findViewById(R.id.homeSessionSub)
    distroShaText = findViewById(R.id.distroShaText)
    navLabels[SCREEN_HOME] = findViewById(R.id.navHomeLabel)
    navLabels[SCREEN_TERMINAL] = findViewById(R.id.navTerminalLabel)
    navLabels[SCREEN_AGENTS] = findViewById(R.id.navAgentsLabel)
    navLabels[SCREEN_SETTINGS] = findViewById(R.id.navSettingsLabel)
    navPills[SCREEN_HOME] = findViewById(R.id.navHomePill)
    navPills[SCREEN_TERMINAL] = findViewById(R.id.navTerminalPill)
    navPills[SCREEN_AGENTS] = findViewById(R.id.navAgentsPill)
    navPills[SCREEN_SETTINGS] = findViewById(R.id.navSettingsPill)
    drawer = findViewById(R.id.drawer)
    bottomNav = findViewById(R.id.bottomNav)
    bottomNav.post {
        val max = resources.getDimensionPixelSize(R.dimen.nav_max_width)
        if (bottomNav.width > max) {
            val params = bottomNav.layoutParams
            params.width = max
            bottomNav.layoutParams = params
        }
    }
    contentFrame = findViewById(R.id.contentFrame)
    drawerScrim = findViewById(R.id.drawerScrim)
    sessionList = findViewById(R.id.sessionList)
    drawerCount = findViewById(R.id.drawerCount)

    homeStatusDot = findViewById(R.id.homeStatusDot)
    homeStatusText = findViewById(R.id.homeStatusText)
    homeRootfsSize = findViewById(R.id.homeRootfsSize)
    homeSessionStatus = findViewById(R.id.homeSessionStatus)
    homeStorageFree = findViewById(R.id.homeStorageFree)
    homeOpenButton = findViewById(R.id.homeOpenButton)

    distroStatusDot = findViewById(R.id.distroStatusDot)
    distroStatusText = findViewById(R.id.distroStatusText)
    distroDetailSize = findViewById(R.id.distroDetailSize)
    distroReinstallButton = findViewById(R.id.distroReinstallButton)
    distroDeleteButton = findViewById(R.id.distroDeleteButton)
    distroDangerZone = findViewById(R.id.distroDangerZone)

    terminalView = findViewById(R.id.terminalView)
    extraKeysBox = findViewById(R.id.extraKeysBox)

    overlay = findViewById(R.id.overlay)
    overlayTitle = findViewById(R.id.overlayTitle)
    overlayText = findViewById(R.id.overlayText)
    overlayPercent = findViewById(R.id.overlayPercent)
    overlayProgress = findViewById(R.id.overlayProgress)
    overlaySize = findViewById(R.id.overlaySize)
    overlaySpeed = findViewById(R.id.overlaySpeed)
    overlayCurrent = findViewById(R.id.overlayCurrent)
    overlaySteps = findViewById(R.id.overlaySteps)
    overlayStepViews = arrayOf(
        findViewById(R.id.overlayStepDownload),
        findViewById(R.id.overlayStepVerify),
        findViewById(R.id.overlayStepExtract),
        findViewById(R.id.overlayStepFinish)
    )
    overlayButton = findViewById(R.id.overlayButton)
    overlayButton2 = findViewById(R.id.overlayButton2)
    distroChangeVersionButton = findViewById(R.id.distroChangeVersionButton)
    homeUbuntuTitle = findViewById(R.id.homeUbuntuTitle)
    snackbarText = findViewById(R.id.snackbarText)
    toolchainNdkStatus = findViewById(R.id.toolchainNdkStatus)
    toolchainCmakeStatus = findViewById(R.id.toolchainCmakeStatus)
    toolchainNdkDot = findViewById(R.id.toolchainNdkDot)
    toolchainCmakeDot = findViewById(R.id.toolchainCmakeDot)
    toolchainNote = findViewById(R.id.toolchainNote)
    toolchainInstallButton = findViewById(R.id.toolchainInstallButton)
    toolchainCheckButton = findViewById(R.id.toolchainCheckButton)
    toolchainVersionsButton = findViewById(R.id.toolchainVersionsButton)
    toolchainDeleteButton = findViewById(R.id.toolchainDeleteButton)

    Motion.pressFeedback(homeOpenButton)
    Motion.pressFeedback(distroChangeVersionButton)
    Motion.pressFeedback(distroReinstallButton)
    Motion.pressFeedback(distroDeleteButton)
    Motion.pressFeedback(toolchainInstallButton)
    Motion.pressFeedback(toolchainCheckButton)
    Motion.pressFeedback(toolchainVersionsButton)
    Motion.pressFeedback(toolchainDeleteButton)
    Motion.pressFeedback(overlayButton)
    Motion.pressFeedback(overlayButton2)
    for (id in intArrayOf(
        R.id.drawerClose, R.id.drawerAdd, R.id.drawerKillAll,
        R.id.agentAddCustom, R.id.agentChatBack, R.id.agentChatMenu,
        R.id.agentAttach, R.id.agentSend, R.id.agentScrollDown,
        R.id.agentAttachExpanded, R.id.agentSendExpanded,
        R.id.agentMic, R.id.agentMicExpanded,
        R.id.agentModeButton, R.id.agentModelButton,
        R.id.agentThinkButton, R.id.settingsCursorBlock,
        R.id.settingsCursorUnderline, R.id.settingsCursorBar
    )) {
        Motion.pressFeedback(findViewById<View>(id))
    }
}

internal fun MainActivity.setupNavigation() {
    for (i in navItems.indices) {
        val screen = i
        navItems[i]!!.contentDescription = navLabels[i]?.text
        Motion.pressFeedback(navItems[i], 0.97f)
        navItems[i]!!.setOnClickListener {
            if (screen == SCREEN_TERMINAL) {
                openTerminal()
            } else {
                showScreen(screen)
            }
        }
    }
}

internal fun MainActivity.tintNavAgentsIcon(selected: Boolean) {
    navAgentsIcon?.setColorFilter(
        if (selected) Color.WHITE else getColor(R.color.text_muted)
    )
}

internal fun MainActivity.showScreen(screen: Int) {
    val previous = currentScreen
    currentScreen = screen
    if (screen != SCREEN_TERMINAL) {
        hideDrawerNow()
        // TerminalView yang GONE tidak boleh menahan fokus/IME:
        // keyboard bisa terikat ke terminal tersembunyi dan
        // ketikan composer hilang.
        if (terminalView.hasFocus()) terminalView.clearFocus()
    }
    val agentsTarget: View? =
        if (screen == SCREEN_AGENTS && agentsController != null) {
            if (agentsController!!.isChatVisible()) screenAgentChat
            else screenAgents
        } else {
            null
        }
    val target: View? = when (screen) {
        SCREEN_HOME -> screenHome
        SCREEN_TERMINAL -> screenTerminal
        SCREEN_AGENTS -> agentsTarget
        else -> screenSettings
    }
    val wasAgentsVisible = screenAgents.visibility == View.VISIBLE ||
        screenAgentChat.visibility == View.VISIBLE
    for (view in arrayOf(
        screenHome, screenTerminal, screenAgents,
        screenAgentChat, screenSettings
    )) {
        if (view !== target) Motion.hide(view)
    }
    if (screen != SCREEN_AGENTS &&
        (wasAgentsVisible || previous == SCREEN_AGENTS)
    ) {
        agentsController?.onHideAgents()
    }
    if (target != null) {
        if (screen != previous &&
            target.visibility != View.VISIBLE
        ) {
            val direction = if (screen > previous) 1f else -1f
            Motion.enter(
                target,
                direction * 14 * resources.displayMetrics.density
            )
        } else {
            target.visibility = View.VISIBLE
        }
    }
    for (i in navItems.indices) {
        val selected = i == screen
        navPills[i]!!.setBackgroundResource(
            if (selected) R.drawable.bg_nav_selected else 0
        )
        val color = if (selected) Color.WHITE else getColor(R.color.text_muted)
        navIcons[i]?.setTextColor(color)
        if (i == SCREEN_AGENTS) tintNavAgentsIcon(selected)
        navLabels[i]!!.setTextColor(color)
        navLabels[i]!!.visibility = if (selected) View.VISIBLE else View.GONE
        if (selected && screen != previous) {
            Motion.pop(navPills[i]!!)
        } else if (!selected) {
            Motion.reset(navPills[i]!!)
        }
    }
    navSettingsIcon?.setColorFilter(
        if (screen == SCREEN_SETTINGS) Color.WHITE
        else getColor(R.color.text_muted)
    )
    if (screen == SCREEN_TERMINAL) {
        terminalView.requestFocus()
        terminalView.onScreenUpdated()
    }
    if (screen == SCREEN_AGENTS && agentsController != null) {
        if (agentsController!!.isChatVisible()) {
            agentsController!!.onShowChat()
        } else {
            agentsController!!.onShowAgents()
        }
    }
    updateBottomNavVisibility()
    refreshStatus()
}
