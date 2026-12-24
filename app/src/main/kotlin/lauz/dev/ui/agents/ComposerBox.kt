package lauz.dev.ui.agents

import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import lauz.dev.R
import lauz.dev.core.json.Json
import lauz.dev.ui.common.BottomSheet
import lauz.dev.ui.common.Motion
import lauz.dev.ui.font
import lauz.dev.ui.showSnackbar

// ---------- chatbox pill ala Claude ----------

/* Keadaan tertutup: pill melayang (+ | Message <agent> | mic |
   lingkaran terang). Fokus/keyboard naik: mengembang jadi
   rounded rectangle, teks di atas, baris bawah + / mode /
   chip model+effort / mic / kirim. EditText tidak pernah
   pindah parent, jadi fokus dan kursor tidak hilang saat
   transisi; tombol +/mic/kirim ada dua set (pill dan bar)
   yang disinkronkan refreshComposerSend(). */

internal fun AgentsController.bindComposerBox() {
    composerBox = activity.findViewById(R.id.agentComposerBox)
    composerBar = activity.findViewById(R.id.agentComposerBar)
    attachButton = activity.findViewById(R.id.agentAttach)
    attachExpanded = activity.findViewById(R.id.agentAttachExpanded)
    micButton = activity.findViewById(R.id.agentMic)
    micExpanded = activity.findViewById(R.id.agentMicExpanded)
    sendExpanded = activity.findViewById(R.id.agentSendExpanded)
    attachmentChip = activity.findViewById(R.id.agentAttachmentChip)
    val bg = GradientDrawable()
    bg.shape = GradientDrawable.RECTANGLE
    bg.setColor(0xFF16161C.toInt())
    bg.setStroke(dp(1f), 0x33FFFFFF)
    bg.cornerRadius = dp(28f).toFloat()
    composerBg = bg
    composerBox?.background = bg
    speechAvailable = try {
        activity.packageManager.queryIntentActivities(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), 0
        ).isNotEmpty()
    } catch (e: Exception) {
        false
    }
    val micTint = color(R.color.text_primary)
    micButton?.setColorFilter(micTint)
    micExpanded?.setColorFilter(micTint)
    attachButton?.setOnClickListener { showAddToChatSheet() }
    attachExpanded?.setOnClickListener { showAddToChatSheet() }
    micButton?.setOnClickListener { startVoiceInput() }
    micExpanded?.setOnClickListener { startVoiceInput() }
    sendExpanded?.setOnClickListener {
        if (AgentsController.busy) cancelPrompt() else sendPrompt()
    }
    attachmentChip?.setOnClickListener {
        clearAttachment()
        refreshAttachmentChip()
        refreshComposerSend()
    }
    setComposerExpanded(false, animate = false)
    refreshComposerSend()
    refreshAttachmentChip()
}

internal fun AgentsController.setComposerExpanded(
    expanded: Boolean,
    animate: Boolean = true
) {
    if (composerExpanded == expanded && composerBar != null &&
        (composerBar!!.visibility == View.VISIBLE) == expanded
    ) {
        return
    }
    composerExpanded = expanded
    val bar = composerBar ?: return
    val topButtons = listOf(attachButton, sendButton)
    if (expanded) {
        for (button in topButtons) button?.visibility = View.GONE
        micButton?.visibility = View.GONE
        micExpanded?.visibility =
            if (speechAvailable) View.VISIBLE else View.GONE
        bar.visibility = View.VISIBLE
        if (animate && Motion.enabled(bar)) {
            bar.alpha = 0f
            bar.translationY = dp(8f).toFloat()
            bar.animate().alpha(1f).translationY(0f)
                .setDuration(180).setInterpolator(Motion.easing)
                .withStartAction(null).withEndAction(null).start()
        } else {
            Motion.reset(bar)
        }
    } else {
        bar.animate().cancel()
        bar.visibility = View.GONE
        Motion.reset(bar)
        for (button in topButtons) button?.visibility = View.VISIBLE
        micButton?.visibility =
            if (speechAvailable) View.VISIBLE else View.GONE
    }
    val bg = composerBg ?: return
    val from = bg.cornerRadius
    val to = dp(if (expanded) 24f else 28f).toFloat()
    if (animate && Motion.enabled(bar) && from != to) {
        ValueAnimator.ofFloat(from, to).apply {
            duration = 180
            interpolator = Motion.easing
            addUpdateListener { bg.cornerRadius = it.animatedValue as Float }
            start()
        }
    } else {
        bg.cornerRadius = to
    }
    refreshComposerSend()
}

/** Keyboard turun: pill lagi, kecuali teks panjang/multiline
 *  atau ada lampiran (tetap mengembang supaya tidak sempit). */
internal fun AgentsController.onComposerKeyboardChanged(open: Boolean) {
    if (open) {
        if (composer?.hasFocus() == true) setComposerExpanded(true)
        return
    }
    val text = composer?.text?.toString() ?: ""
    val keep = text.contains('\n') || text.length > 60 ||
        attachmentBase64 != null
    if (!keep && composerExpanded) {
        setComposerExpanded(false)
        composer?.clearFocus()
    }
}

internal fun AgentsController.refreshComposerSend() {
    val hasText = !(composer?.text?.toString()?.trim().isNullOrEmpty()) ||
        attachmentBase64 != null
    val busy = AgentsController.busy
    val waiting = AgentsController.starting ||
        AgentsController.pendingPrompt != null
    val glyph = when {
        busy -> "■"
        waiting -> "…"
        else -> "↑"
    }
    val lit = busy || hasText
    for (button in listOf(sendButton, sendExpanded)) {
        button ?: continue
        button.text = glyph
        button.setBackgroundResource(
            if (lit) R.drawable.bg_circle_light else R.drawable.bg_circle_dim
        )
        button.setTextColor(
            if (lit) 0xFF111116.toInt() else color(R.color.text_faint)
        )
        button.contentDescription = if (busy) "Stop" else "Send"
    }
}

internal fun AgentsController.refreshAttachmentChip() {
    val chip = attachmentChip ?: return
    val name = attachmentName
    if (name.isNullOrEmpty()) {
        chip.visibility = View.GONE
    } else {
        chip.text = "▣  " + name + "   ✕"
        chip.visibility = View.VISIBLE
    }
}

// ---------- Add to chat ----------

internal fun AgentsController.showAddToChatSheet() {
    val sheet = BottomSheet(activity, 0.5f)
    val box = LinearLayout(activity)
    box.orientation = LinearLayout.VERTICAL
    box.setPadding(dp(18f), dp(6f), dp(18f), dp(16f))
    sheet.content().addView(
        box, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    )
    box.addView(text("Add to chat", 20f, color(R.color.text_primary), "sansm"))
    val row = LinearLayout(activity)
    row.orientation = LinearLayout.HORIZONTAL
    val rowParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )
    rowParams.topMargin = dp(14f)
    box.addView(row, rowParams)
    fun card(iconRes: Int, label: String, mime: String, first: Boolean) {
        val card = LinearLayout(activity)
        card.orientation = LinearLayout.VERTICAL
        card.gravity = Gravity.CENTER
        card.background = glass(
            AgentsController.GLASS_DEEP, AgentsController.GLASS_BORDER, 18f
        )
        card.isClickable = true
        card.isFocusable = true
        val circle = FrameLayout(activity)
        circle.setBackgroundResource(R.drawable.bg_circle_dark)
        val icon = iconView(iconRes, color(R.color.text_primary), 24)
        val iconParams = FrameLayout.LayoutParams(dp(24f), dp(24f))
        iconParams.gravity = Gravity.CENTER
        circle.addView(icon, iconParams)
        card.addView(circle, LinearLayout.LayoutParams(dp(52f), dp(52f)))
        val labelView = text(label, 14.5f, color(R.color.text_primary), "sans")
        val labelParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        labelParams.topMargin = dp(10f)
        card.addView(labelView, labelParams)
        card.setOnClickListener {
            sheet.dismiss()
            pickAttachment(mime)
        }
        val params = LinearLayout.LayoutParams(0, dp(108f), 1f)
        if (!first) params.leftMargin = dp(10f)
        row.addView(card, params)
    }
    card(R.drawable.ic_image, "Photos", "image/*", true)
    card(R.drawable.ic_folder, "Files", "*/*", false)
    sheet.show()
}

// ---------- voice input ----------

internal fun AgentsController.startVoiceInput() {
    if (!speechAvailable) return
    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    intent.putExtra(
        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
    )
    intent.putExtra(
        RecognizerIntent.EXTRA_PROMPT,
        "Message " + (AgentsController.activeAgent?.name ?: "agent")
    )
    try {
        activity.startActivityForResult(
            intent, AgentsController.REQUEST_SPEECH
        )
    } catch (e: Exception) {
        activity.showSnackbar("Voice input isn't available on this phone")
    }
}

internal fun AgentsController.onVoiceResult(spoken: String?) {
    if (spoken.isNullOrBlank()) return
    val field = composer ?: return
    val existing = field.text.toString()
    val joined = if (existing.isBlank()) spoken.trim()
        else existing.trimEnd() + " " + spoken.trim()
    field.setText(joined)
    field.setSelection(field.text.length)
    field.requestFocus()
    setComposerExpanded(true)
    refreshComposerSend()
}

// ---------- sheet Select model + Effort/Mode ----------

internal fun AgentsController.showModelSheet() {
    if (AgentsController.starting || AgentsController.sessionId == null) {
        activity.showSnackbar(
            "Setting up " +
                (AgentsController.activeAgent?.name ?: "agent") +
                "… hang on a moment"
        )
        return
    }
    val modelOption = configOption("model", "model")
    val models = AgentsController.models
    if (modelOption == null && models == null && effortOption() == null) {
        activity.showSnackbar("Models aren't available from this agent yet")
        return
    }
    val sheet = BottomSheet(activity, 0.86f)
    val pages = FrameLayout(activity)
    // Halaman-halaman sheet harus opaque: sub-halaman yang
    // transparan membuat daftar model di belakangnya tembus
    // dan bertumpuk (bug v9.10). Warna sama permukaan sheet.
    pages.setBackgroundColor(0xFF0B0B10.toInt())
    pages.clipChildren = true
    pages.clipToPadding = true
    sheet.content().addView(
        pages, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    )
    val mainPage = LinearLayout(activity)
    mainPage.setBackgroundColor(0xFF0B0B10.toInt())
    mainPage.orientation = LinearLayout.VERTICAL
    mainPage.setPadding(dp(20f), dp(6f), dp(20f), dp(12f))
    pages.addView(
        mainPage, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    )
    val subPage = LinearLayout(activity)
    subPage.setBackgroundColor(0xFF0B0B10.toInt())
    subPage.isClickable = true
    subPage.orientation = LinearLayout.VERTICAL
    subPage.setPadding(dp(20f), dp(6f), dp(20f), dp(12f))
    subPage.visibility = View.GONE
    pages.addView(
        subPage, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    )

    fun slideToSub() {
        val width = pages.width.toFloat().takeIf { it > 0f }
            ?: dp(360f).toFloat()
        mainPage.animate().cancel()
        subPage.animate().cancel()
        mainPage.visibility = View.VISIBLE
        mainPage.alpha = 1f
        mainPage.translationX = 0f
        subPage.visibility = View.VISIBLE
        subPage.alpha = 1f
        // Fit-content sub-halaman saja: mainPage ditandai
        // inactive supaya tidak ikut diukur, sheet menyusut
        // bersamaan animasi geser.
        mainPage.tag = "sheet-inactive"
        sheet.refitToContent()
        if (Motion.enabled(pages)) {
            subPage.translationX = width
            subPage.animate().translationX(0f).setDuration(240)
                .setInterpolator(Motion.easing)
                .withStartAction(null)
                .withEndAction {
                    // Sembunyikan penuh: tidak ada sisa daftar
                    // model yang tembus/bertumpuk di belakang.
                    mainPage.visibility = View.INVISIBLE
                    mainPage.translationX = 0f
                    mainPage.alpha = 1f
                }.start()
            mainPage.animate().translationX(-width * 0.25f)
                .setDuration(240).setInterpolator(Motion.easing)
                .withStartAction(null).withEndAction(null).start()
        } else {
            subPage.translationX = 0f
            mainPage.visibility = View.INVISIBLE
            sheet.refitToContent()
        }
    }
    fun slideBack() {
        val width = pages.width.toFloat().takeIf { it > 0f }
            ?: dp(360f).toFloat()
        mainPage.animate().cancel()
        subPage.animate().cancel()
        mainPage.visibility = View.VISIBLE
        mainPage.alpha = 1f
        mainPage.tag = null
        // Balik ke daftar model: sheet memanjang lagi
        // mengikuti isi halaman utama.
        sheet.refitToContent()
        if (Motion.enabled(pages)) {
            mainPage.translationX = -width * 0.25f
            subPage.animate().translationX(width).setDuration(220)
                .setInterpolator(Motion.easing)
                .withStartAction(null)
                .withEndAction {
                    subPage.visibility = View.GONE
                    subPage.translationX = 0f
                }
                .start()
            mainPage.animate().translationX(0f)
                .setDuration(220).setInterpolator(Motion.easing)
                .withStartAction(null).withEndAction(null).start()
        } else {
            subPage.visibility = View.GONE
            subPage.translationX = 0f
            mainPage.translationX = 0f
            mainPage.alpha = 1f
        }
    }

    lateinit var renderMain: () -> Unit
    fun openSubPage(
        title: String,
        note: String,
        choices: List<Choice>,
        currentId: String?,
        recommendedId: String?,
        apply: (String) -> Unit
    ) {
        subPage.removeAllViews()
        val header = LinearLayout(activity)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        val back = text("‹", 26f, color(R.color.text_primary), "sans")
        back.gravity = Gravity.CENTER
        back.setBackgroundResource(R.drawable.bg_icon_circle)
        back.setOnClickListener { slideBack() }
        header.addView(back, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        val titleView = text(title, 20f, color(R.color.text_primary), "sansm")
        val titleParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        )
        titleParams.leftMargin = dp(12f)
        header.addView(titleView, titleParams)
        val closeSub = text("✕", 16f, color(R.color.text_muted), "sans")
        closeSub.gravity = Gravity.CENTER
        closeSub.setBackgroundResource(R.drawable.bg_icon_circle)
        closeSub.setOnClickListener { sheet.dismiss() }
        header.addView(closeSub,
            LinearLayout.LayoutParams(dp(40f), dp(40f)))
        subPage.addView(header)
        if (note.isNotEmpty()) {
            val noteView = text(note, 13.5f, color(R.color.text_muted), "sans")
            val noteParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            noteParams.topMargin = dp(10f)
            noteParams.bottomMargin = dp(6f)
            subPage.addView(noteView, noteParams)
        }
        val scroll = ScrollView(activity)
        scroll.isVerticalScrollBarEnabled = false
        val list = LinearLayout(activity)
        list.orientation = LinearLayout.VERTICAL
        scroll.addView(list)
        subPage.addView(
            scroll, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )
        sheet.registerScrollable(scroll)
        var first = true
        for (choice in choices) {
            if (!first) list.addView(listDivider())
            first = false
            val shown = if (choice.id == recommendedId) {
                Choice(
                    choice.id, choice.name,
                    listOf(choice.desc, "Recommended")
                        .filter { it.isNotEmpty() }.joinToString(" · "),
                    choice.group
                )
            } else {
                choice
            }
            list.addView(choiceRow(shown, choice.id == currentId, title) {
                apply(choice.id)
                renderMain()
                slideBack()
            })
        }
        slideToSub()
    }

    fun settingRow(label: String, value: String, action: () -> Unit): View {
        val row = LinearLayout(activity)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.minimumHeight = dp(52f)
        row.setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
        row.background = glassRipple(false)
        row.addView(
            text(label, 15.5f, color(R.color.text_primary), "sans"),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        row.addView(text(value, 14.5f, color(R.color.text_muted), "sans"))
        val chevron = text("›", 20f, color(R.color.text_faint), "sans")
        val chevronParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        chevronParams.leftMargin = dp(8f)
        row.addView(chevron, chevronParams)
        row.setOnClickListener { action() }
        return row
    }

    renderMain = {
        mainPage.removeAllViews()
        val titleRow = LinearLayout(activity)
        titleRow.orientation = LinearLayout.HORIZONTAL
        titleRow.gravity = Gravity.CENTER_VERTICAL
        titleRow.addView(
            text("Select model", 21f, color(R.color.text_primary), "sansm"),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        val close = text("✕", 16f, color(R.color.text_muted), "sans")
        close.gravity = Gravity.CENTER
        close.setBackgroundResource(R.drawable.bg_icon_circle)
        close.setOnClickListener { sheet.dismiss() }
        titleRow.addView(close, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        mainPage.addView(titleRow)
        val agent = AgentsController.activeAgent
        if (agent != null) {
            val subRow = LinearLayout(activity)
            subRow.orientation = LinearLayout.HORIZONTAL
            subRow.gravity = Gravity.CENTER_VERTICAL
            val subParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            subParams.topMargin = dp(6f)
            subRow.addView(agentIconView(agent, 24))
            val sub = text(agent.name, 15f, color(R.color.text_muted), "sans")
            val subTextParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            subTextParams.leftMargin = dp(8f)
            subRow.addView(sub, subTextParams)
            mainPage.addView(subRow, subParams)
        }
        val choices = modelChoices()
        val currentId = modelOption?.let { Json.str(it, "currentValue") }
            ?: Json.str(models, "currentModelId")
        val search = if (choices.size > 8) {
            input("Search models").also { field ->
                setSearchIcon(field)
                field.background = glass(
                    AgentsController.GLASS_DEEP,
                    AgentsController.GLASS_BORDER, 14f
                )
                val params = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(48f)
                )
                params.topMargin = dp(10f)
                mainPage.addView(field, params)
                field.setOnFocusChangeListener { _, hasFocus ->
                    if (hasFocus) sheet.expandFull()
                }
            }
        } else {
            null
        }
        val scroll = ScrollView(activity)
        scroll.isVerticalScrollBarEnabled = false
        val list = LinearLayout(activity)
        list.orientation = LinearLayout.VERTICAL
        scroll.addView(list)
        val scrollParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        )
        scrollParams.topMargin = dp(10f)
        mainPage.addView(scroll, scrollParams)
        sheet.registerScrollable(scroll)
        fun renderList() {
            list.removeAllViews()
            val query = search?.text?.toString()?.trim()
                ?.lowercase(Locale.getDefault()) ?: ""
            var lastGroup: String? = null
            var firstChoice = true
            var shown = 0
            for (choice in choices) {
                if (query.isNotEmpty() &&
                    !(choice.name + " " + choice.id)
                        .lowercase(Locale.getDefault()).contains(query)
                ) {
                    continue
                }
                shown++
                if (choice.group.isNotEmpty() && choice.group != lastGroup) {
                    lastGroup = choice.group
                    val groupRow = LinearLayout(activity)
                    groupRow.orientation = LinearLayout.HORIZONTAL
                    groupRow.gravity = Gravity.CENTER_VERTICAL
                    groupRow.setPadding(dp(4f), dp(10f), 0, dp(4f))
                    groupRow.addView(modelIconView(choice.group, 18))
                    val groupLabel = text(
                        choice.group, 13.5f, color(R.color.text_muted), "sansm"
                    )
                    groupLabel.setPadding(dp(7f), 0, 0, 0)
                    groupRow.addView(groupLabel)
                    list.addView(groupRow)
                    firstChoice = true
                }
                if (!firstChoice) list.addView(listDivider())
                firstChoice = false
                list.addView(choiceRow(choice, choice.id == currentId, "Model") {
                    sheet.dismiss()
                    applyModelChoice(choice.id)
                })
            }
            if (shown == 0) {
                val empty = text(
                    if (choices.isEmpty()) "This agent offers no models."
                    else "No matches.",
                    14f, color(R.color.text_muted), "sans"
                )
                empty.setPadding(dp(4f), dp(20f), 0, dp(20f))
                list.addView(empty)
            }
        }
        if (search != null) {
            search.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(
                    s: CharSequence?, start: Int, count: Int, after: Int
                ) {
                }

                override fun onTextChanged(
                    s: CharSequence?, start: Int, before: Int, count: Int
                ) {
                    renderList()
                }

                override fun afterTextChanged(s: android.text.Editable?) {}
            })
        }
        renderList()
        val effort = effortOption()
        if (effort != null) {
            mainPage.addView(listDivider())
            mainPage.addView(
                settingRow(
                    "Effort", configCurrentName(effort) ?: ""
                ) {
                    val effortChoices = configChoices(effort, false)
                    val recommended = effortChoices.firstOrNull {
                        it.name.equals("Medium", true) ||
                            it.id.equals("medium", true)
                    }?.id
                    openSubPage(
                        "Effort",
                        "Higher effort thinks longer and uses more " +
                            "of your limit.",
                        effortChoices,
                        Json.str(effort, "currentValue"),
                        recommended
                    ) { value -> applyConfigChoice(effort, "Think", value) }
                }
            )
        }
        val modeOption = configOption("mode", "mode", "agent")
        val modesMap = AgentsController.modes
        if (modeOption != null || modesMap != null) {
            val modeName = if (modeOption != null) {
                configCurrentName(modeOption) ?: ""
            } else {
                val current = Json.str(modesMap, "currentModeId", "") ?: ""
                modeChoices().firstOrNull { it.id == current }?.name ?: current
            }
            mainPage.addView(listDivider())
            mainPage.addView(
                settingRow("Mode", modeName) {
                    if (modeOption != null) {
                        openSubPage(
                            "Mode", "", configChoices(modeOption, false),
                            Json.str(modeOption, "currentValue"), null
                        ) { value -> applyConfigChoice(modeOption, "Mode", value) }
                    } else {
                        openSubPage(
                            "Mode", "", modeChoices(),
                            Json.str(modesMap, "currentModeId"), null
                        ) { value -> applyModeChoice(value) }
                    }
                }
            )
        }
    }
    renderMain()
    sheet.show()
}
