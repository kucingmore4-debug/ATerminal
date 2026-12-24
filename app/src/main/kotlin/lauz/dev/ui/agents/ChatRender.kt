package lauz.dev.ui.agents

import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.IdentityHashMap
import lauz.dev.R
import lauz.dev.core.markdown.Markdown

// ---------- animasi murah ----------

/** Skala durasi animator sistem; 0 = animasi dimatikan user.
 *  Durasi ViewPropertyAnimator sendiri sudah diskalakan
 *  framework, jadi di sini cukup hormati keadaan mati supaya
 *  alpha tidak tertinggal 0. */
internal fun AgentsController.animatorScale(): Float {
    return try {
        Settings.Global.getFloat(activity.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    } catch (ignored: Exception) {
        1f
    }
}

/** Expand Thought/tool/details: fade+geser kecil saja, tanpa
 *  animasi tinggi yang memaksa relayout seluruh chat. */
internal fun AgentsController.animateExpandIn(body: View) {
    body.animate().cancel()
    body.visibility = View.VISIBLE
    if (animatorScale() == 0f) {
        body.alpha = 1f
        body.translationY = 0f
        return
    }
    body.alpha = 0f
    body.translationY = -dp(4).toFloat()
    body.animate().alpha(1f).translationY(0f)
        .setDuration(160L)
        .setInterpolator(DecelerateInterpolator())
        .withEndAction {
            body.alpha = 1f
            body.translationY = 0f
        }
        .start()
}

internal fun AgentsController.animateCollapseOut(body: View) {
    body.animate().cancel()
    body.alpha = 1f
    body.translationY = 0f
    body.visibility = View.GONE
}

/** Kartu baru masuk: fade+slide sekali saat pertama muncul,
 *  bukan tiap render ulang/rebuild. */
internal fun AgentsController.animateCardIn(view: View) {
    if (animatorScale() == 0f) return
    view.animate().cancel()
    view.alpha = 0f
    view.translationY = dp(10).toFloat()
    view.animate().alpha(1f).translationY(0f)
        .setDuration(200L)
        .setInterpolator(DecelerateInterpolator())
        .withEndAction {
            view.alpha = 1f
            view.translationY = 0f
        }
        .start()
}

// ---------- render chat ----------

internal fun AgentsController.isNearChatBottom(): Boolean {
    val scroll = chatScroll ?: return true
    val messages = chatMessages ?: return true
    val content = messages.height
    val viewport = scroll.height
    if (content <= viewport) return true
    return content - (scroll.scrollY + viewport) <= dp(140)
}

private var pendingScrollView: View? = null
private var pendingScrollSmooth = false

internal fun AgentsController.scrollChatToBottom(smooth: Boolean) {
    // Pill "scroll down" adalah satu-satunya pemanggil smooth:
    // bila jendela render dipin ke pesan lama, lompat ke
    // jendela terbaru dulu, bukan ke bawah jendela lama.
    if (smooth && windowPinned) {
        windowPinned = false
        forceScrollBottom = true
        renderChat()
        return
    }
    val scroll = chatScroll ?: return
    stickToBottom = true
    scrollDownPill?.visibility = View.GONE
    if (pendingScrollView === scroll) {
        // Sudah ada scroll terjadwal; ia membaca tinggi terbaru
        // saat jalan, jadi post tambahan per render tidak perlu.
        pendingScrollSmooth = pendingScrollSmooth && smooth
        return
    }
    pendingScrollView = scroll
    pendingScrollSmooth = smooth
    scroll.post {
        if (pendingScrollView !== scroll) return@post
        pendingScrollView = null
        if (chatScroll !== scroll) return@post
        // JANGAN fullScroll(FOCUS_DOWN): ScrollView.fullScroll
        // memindahkan fokus ke komponen focusable terbawah di
        // area terlihat, yaitu TextView markdown selectable di
        // chat. Itu mencuri fokus/kursor dari composer tiap
        // keyboard naik (layout menyusut -> scroll ke bawah),
        // sehingga ketikan masuk ke TextView non-editable dan
        // hilang. scrollTo murni menggeser tanpa sentuh fokus.
        val targetY = chatMessages?.height ?: 0
        if (pendingScrollSmooth) {
            scroll.smoothScrollTo(0, targetY)
        } else {
            scroll.scrollTo(0, targetY)
        }
    }
}

private var headerController: WeakReference<AgentsController>? = null
private var chromeGateController: WeakReference<AgentsController>? = null
private var lastHeaderTitle: String? = null
private var lastHeaderAgentId: String? = null
private var lastHeaderCwd: String? = null
private var lastSlashCommands: Any? = null
private var lastComposerLength = -1
private var lastConfigOptions: Any? = null
private var lastModes: Any? = null
private var lastModels: Any? = null
private var lastSelectorAgentId: String? = null
private var lastSendState = -1
private var lastLoadEarlierText: String? = null

internal fun AgentsController.updateChatHeader() {
    val agent = AgentsController.activeAgent ?: return
    val titleView = chatTitle ?: return
    val title = AgentsController.sessionTitle
    val shownTitle = if (title.isEmpty()) agent.name else title
    if (headerController?.get() === this &&
        lastHeaderTitle == shownTitle &&
        lastHeaderAgentId == agent.id &&
        lastHeaderCwd == AgentsController.cwd) {
        return
    }
    headerController = WeakReference(this)
    lastHeaderTitle = shownTitle
    lastHeaderAgentId = agent.id
    lastHeaderCwd = AgentsController.cwd
    titleView.text = shownTitle
    updateSubtitle()
    composer?.hint = "Message " + agent.name
}

/** Bagian chrome di sekitar chat hanya diperbarui bila
 *  sumbernya berubah; render streaming 15x/detik tidak boleh
 *  membangun ulang saran slash / selector / tombol kirim. */
private fun AgentsController.updateChatChrome() {
    val sameController = chromeGateController?.get() === this
    val commands = AgentsController.availableCommands
    val composerLength = composer?.text?.length ?: -1
    if (!sameController || lastSlashCommands !== commands ||
        lastComposerLength != composerLength) {
        lastSlashCommands = commands
        lastComposerLength = composerLength
        updateSlashSuggestions()
    }
    renderContextBar()
    val agentId = AgentsController.activeAgent?.id
    if (!sameController ||
        lastConfigOptions !== AgentsController.configOptions ||
        lastModes !== AgentsController.modes ||
        lastModels !== AgentsController.models ||
        lastSelectorAgentId != agentId) {
        lastConfigOptions = AgentsController.configOptions
        lastModes = AgentsController.modes
        lastModels = AgentsController.models
        lastSelectorAgentId = agentId
        refreshSelectorButtons()
    }
    val sendState = when {
        AgentsController.busy -> 2
        AgentsController.starting ||
            AgentsController.pendingPrompt != null -> 1
        else -> 0
    }
    if (!sameController || lastSendState != sendState) {
        lastSendState = sendState
        updateSendButton()
    }
    if (chromeGateController?.get() !== this) {
        chromeGateController = WeakReference(this)
    }
}

/** Penanda isi entry; view hanya dibangun ulang bila berubah.
 *  Memakai identityHashCode + panjang (O(1)), bukan hashCode
 *  isi string besar yang belum ter-cache. */
internal fun AgentsController.entrySignature(
    entry: AgentsController.Entry
): String {
    if ("thought" == entry.kind) {
        return "thought|" + (AgentsController.activeAgent?.id ?: "")
    }
    val compacting = "compaction" == entry.kind
            && "Compacted" != entry.title
            && "Compaction failed" != entry.title
    val sb = StringBuilder(96)
    sb.append(entry.kind).append('|')
        .append(AgentsController.activeAgent?.id ?: "").append('|')
        .append(System.identityHashCode(entry.text)).append(':')
        .append(entry.text.length).append('|')
        .append(System.identityHashCode(entry.title)).append('|')
        .append(System.identityHashCode(entry.status)).append('|')
        .append(System.identityHashCode(entry.filePath)).append('|')
        .append(entry.fileCreated).append('|')
    if (compacting) {
        sb.append(entry.detail.length / 2000)
    } else {
        sb.append(System.identityHashCode(entry.detail)).append(':')
            .append(entry.detail.length)
    }
    sb.append('|')
        .append(System.identityHashCode(entry.fileOldText)).append(':')
        .append(entry.fileOldText?.length ?: -1).append('|')
        .append(System.identityHashCode(entry.fileNewText)).append(':')
        .append(entry.fileNewText.length)
    return sb.toString()
}

/** Keadaan signature per entry tanpa alokasi string: bandingkan
 *  referensi string-nya langsung. String immutable, jadi
 *  referensi sama berarti isi sama. */
private class EntrySigState {
    var controller: WeakReference<AgentsController>? = null
    var kind = ""
    var agentId: String? = null
    var text: String? = null
    var title: String? = null
    var status: String? = null
    var detail: String? = null
    var filePath: String? = null
    var fileOldText: String? = null
    var fileNewText: String? = null
    var fileCreated = false
    var detailBucket = -1
    var expandedSynced = false
    var thoughtEndedAt = -1L
    var thoughtLabel: String? = null
}

private val entrySigStates =
    IdentityHashMap<AgentsController.Entry, EntrySigState>()

private fun AgentsController.sigStateFor(
    entry: AgentsController.Entry
): EntrySigState? {
    val state = entrySigStates[entry] ?: return null
    return if (state.controller?.get() === this) state else null
}

private fun AgentsController.storeSigState(
    entry: AgentsController.Entry
) {
    var state = entrySigStates[entry]
    if (state == null) {
        state = EntrySigState()
        entrySigStates[entry] = state
    }
    state.controller = WeakReference(this)
    state.kind = entry.kind
    state.agentId = AgentsController.activeAgent?.id
    state.text = entry.text
    state.title = entry.title
    state.status = entry.status
    state.detail = entry.detail
    state.filePath = entry.filePath
    state.fileOldText = entry.fileOldText
    state.fileNewText = entry.fileNewText
    state.fileCreated = entry.fileCreated
    state.detailBucket = entry.detail.length / 2000
    state.expandedSynced = entry.expanded
    state.thoughtEndedAt = entry.streamEndedAt
}

private fun AgentsController.sigUnchanged(
    entry: AgentsController.Entry
): Boolean {
    val state = sigStateFor(entry) ?: return false
    if (state.kind != entry.kind ||
        state.agentId != AgentsController.activeAgent?.id) {
        return false
    }
    if (entry.kind == "thought") return true
    if (state.text !== entry.text ||
        state.title !== entry.title ||
        state.status !== entry.status ||
        state.filePath !== entry.filePath ||
        state.fileOldText !== entry.fileOldText ||
        state.fileNewText !== entry.fileNewText ||
        state.fileCreated != entry.fileCreated) {
        return false
    }
    val compacting = entry.kind == "compaction" &&
        entry.title != "Compacted" &&
        entry.title != "Compaction failed"
    return if (compacting) {
        state.detailBucket == entry.detail.length / 2000
    } else {
        state.detail === entry.detail
    }
}

/** Holder render inkremental pesan agent: block prefix yang
 *  sudah stabil (sebelum baris kosong terakhir di luar fence/
 *  details) tidak pernah dibangun ulang; hanya ekor yang
 *  masih mengalir yang di-parse + diganti view-nya. */
private class AgentEntryHolder {
    var body: LinearLayout? = null
    var agentId: String? = null
    var kind = ""
    var stableEnd = 0
    var prefixViewCount = 0
    var stablePrevKind: Markdown.Kind? = null
    var lastText: String? = null
}

private fun AgentsController.updateAgentEntryView(
    entry: AgentsController.Entry, holder: AgentEntryHolder
): Boolean {
    val text = entry.text
    if (holder.lastText === text) return true
    val last = holder.lastText
    if (last != null &&
        (text.length < last.length || !text.startsWith(last))) {
        return false
    }
    val body = holder.body ?: return false
    val newStableEnd = Markdown.stablePrefixEnd(text, holder.stableEnd)
    if (newStableEnd < holder.stableEnd) return false
    if (body.childCount > holder.prefixViewCount) {
        body.removeViews(holder.prefixViewCount,
            body.childCount - holder.prefixViewCount)
    }
    val textColor = color(R.color.text_primary)
    if (newStableEnd > holder.stableEnd) {
        val slice = text.substring(holder.stableEnd, newStableEnd)
        holder.stablePrevKind = appendMarkdownBlocks(body,
            Markdown.parse(slice), 16f, textColor,
            holder.stablePrevKind)
        holder.stableEnd = newStableEnd
        holder.prefixViewCount = body.childCount
    }
    val tail = text.substring(holder.stableEnd)
    if (tail.isNotBlank()) {
        appendMarkdownBlocks(body, Markdown.parse(tail), 16f,
            textColor, holder.stablePrevKind)
    }
    holder.lastText = text
    return true
}

private fun AgentsController.syncThoughtView(
    entry: AgentsController.Entry,
    holder: AgentsController.ThoughtHolder
) {
    val state = sigStateFor(entry)
    if (thoughtStreaming(entry) || state == null ||
        state.thoughtEndedAt != entry.streamEndedAt ||
        state.thoughtLabel == null) {
        val label = thoughtLabel(entry)
        if (state?.thoughtLabel != label) {
            holder.label?.text = label
            state?.thoughtLabel = label
        }
    }
    val body = holder.body ?: return
    if (entry.expanded) {
        if (body.childCount == 0 ||
            (!thoughtStreaming(entry) && holder.plain != null &&
                !holder.markdownRendered)) {
            renderThoughtBody(entry, holder)
        }
        if (body.visibility != View.VISIBLE) {
            body.visibility = View.VISIBLE
        }
    } else if (body.visibility != View.GONE) {
        animateCollapseOut(body)
    }
    if (state?.expandedSynced != entry.expanded) {
        holder.chevron?.text = if (entry.expanded) "⌄" else "›"
    }
}

internal fun AgentsController.viewForEntry(
    entry: AgentsController.Entry
): View {
    if (entry.kind == "compaction") {
        val stream = entry.stream
        if (stream != null &&
            (stream.length / 2000 != entry.detail.length / 2000 ||
                entry.title == "Compacted" ||
                entry.title == "Compaction failed")) {
            flushEntryStream(entry)
        }
    } else {
        flushEntryStream(entry)
    }
    val cached = entryViewCache[entry]
    val cachedView = cached?.view
    if (cached != null && cachedView != null) {
        val tag = cachedView.tag
        if (tag is AgentsController.ThoughtHolder &&
            entry.kind == "thought" && sigUnchanged(entry)) {
            syncThoughtView(entry, tag)
            storeSigState(entry)
            return cachedView
        }
        val unchanged = sigUnchanged(entry)
        if (unchanged &&
            sigStateFor(entry)?.expandedSynced == entry.expanded) {
            return cachedView
        }
        val updatedInPlace = when (tag) {
            is AgentEntryHolder ->
                tag.agentId == AgentsController.activeAgent?.id &&
                    tag.kind == entry.kind &&
                    updateAgentEntryView(entry, tag)
            is ToolCardHolder ->
                if (entry.kind == "tool" &&
                    entry.filePath.isEmpty()) {
                    updateToolCard(entry, tag)
                    true
                } else {
                    false
                }
            is FileCardHolder ->
                if (entry.kind == "tool" &&
                    entry.filePath.isNotEmpty()) {
                    updateFileCard(entry, tag)
                    true
                } else {
                    false
                }
            else -> false
        }
        if (updatedInPlace) {
            cached.signature = entrySignature(entry)
            storeSigState(entry)
            return cachedView
        }
        if (unchanged) return cachedView
    }
    val view = entryView(entry)
    val fresh = AgentsController.CachedEntryView()
    fresh.view = view
    val thought = view.tag as? AgentsController.ThoughtHolder
    if (thought != null) {
        fresh.thought = thought
    }
    fresh.signature = entrySignature(entry)
    entryViewCache[entry] = fresh
    entrySigStates[entry]?.thoughtLabel = null
    storeSigState(entry)
    return view
}

internal fun AgentsController.renderChat() {
    val messages = chatMessages ?: return
    if (AgentsController.replayingSession) return
    cancelScheduledRenderChat()
    lastRenderAt = System.currentTimeMillis()
    val entries = AgentsController.entries
    val prevEntryCount = lastEntryCount
    if (forceScrollBottom) windowPinned = false
    val forceFollow = forceScrollBottom
    forceScrollBottom = false
    val savedScrollY = chatScroll?.scrollY ?: 0
    val savedHeight = messages.height
    updateChatHeader()
    if (entries.size < lastEntryCount) {
        windowPinned = false
        entryViewCache.clear()
        entrySigStates.clear()
        cachedPermission = null
        cachedPermissionView = null
    }
    lastEntryCount = entries.size
    if (entryViewCache.size > entries.size + 64 ||
        entrySigStates.size > entries.size + 64) {
        val alive: MutableSet<AgentsController.Entry> =
            Collections.newSetFromMap(
                IdentityHashMap(entries.size * 2 + 16))
        alive.addAll(entries)
        entryViewCache.keys.retainAll(alive)
        entrySigStates.keys.retainAll(alive)
    }
    // Jendela render: chat sangat panjang hanya render 200 entry
    // terakhir; sisanya bisa dimuat bertahap lewat tombol di atas.
    val total = entries.size
    val start: Int
    if (total <= 200) {
        start = 0
        windowPinned = false
    } else if (windowPinned) {
        start = minOf(windowStart, total - 1)
    } else {
        start = total - 200
    }
    windowStart = start
    val hasBelowWindow = windowPinned && total > start + 200
    val followBottom = !hasBelowWindow &&
        (forceFollow || stickToBottom || isNearChatBottom())
    val desired = ArrayList<View>(total - start + 2)
    // Animasi masuk hanya untuk 1-3 entry yang benar-benar baru
    // (bukan muat sesi / load earlier / rebuild kartu lama).
    val animateNew = prevEntryCount > 0 &&
        total > prevEntryCount && total - prevEntryCount <= 3
    val animateViews: MutableList<View> =
        if (animateNew) ArrayList(3) else ArrayList(0)
    val agent = AgentsController.activeAgent
    if (entries.isEmpty() && agent != null) {
        val loading = AgentsController.loadingSession
        val cwd = AgentsController.cwd
        val sig = agent.name + "|" + cwd + "|" +
                (if (loading) "loading" else "empty")
        var emptyView = cachedEmptyView
        if (emptyView == null || sig != cachedEmptySig) {
            val empty = text(
                if (loading) {
                    "Loading session history…"
                } else {
                    "Chat with " + agent.name +
                            "\n" + cwd +
                            "\n\nDescribe the task below, " +
                            "e.g. \"explain this project's structure\" " +
                            "or /init. You can pick the model/mode " +
                            "right below."
                },
                14, color(R.color.text_muted), "sans")
            empty.gravity = Gravity.CENTER
            empty.setLineSpacing(0f, 1.4f)
            empty.setPadding(dp(20), dp(36), dp(20), dp(20))
            emptyView = empty
            cachedEmptyView = empty
            cachedEmptySig = sig
        }
        desired.add(emptyView!!)
    }
    if (start > 0) {
        var button = loadEarlierButton
        if (button == null) {
            button = text("", 13, color(R.color.accent), "sansm")
            button.gravity = Gravity.CENTER
            button.setPadding(dp(12), dp(9), dp(12), dp(9))
            button.background = glassRipple(false)
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = dp(8)
            button.layoutParams = lp
            button.setOnClickListener {
                windowPinned = true
                windowStart = maxOf(0, windowStart - 200)
                preserveScrollDelta = true
                renderChat()
            }
            loadEarlierButton = button
            lastLoadEarlierText = null
        }
        val buttonText = "Load " + minOf(200, start) +
                " earlier messages (" + start + " hidden)"
        if (lastLoadEarlierText != buttonText) {
            lastLoadEarlierText = buttonText
            button.text = buttonText
        }
        desired.add(button)
    }
    for (i in start until total) {
        val view = viewForEntry(entries[i])
        desired.add(view)
        if (animateNew && i >= prevEntryCount) {
            animateViews.add(view)
        }
    }
    val permission = AgentsController.pendingPermission
    if (permission != null) {
        var permissionView = cachedPermissionView
        if (cachedPermission !== permission || permissionView == null) {
            cachedPermission = permission
            permissionView = permissionView(permission)
            cachedPermissionView = permissionView
            if (prevEntryCount > 0 && animateViews.size < 3) {
                animateViews.add(permissionView)
            }
        }
        desired.add(permissionView!!)
    } else {
        cachedPermission = null
        cachedPermissionView = null
    }
    // Rekonsiliasi anak: view yang tidak berubah tidak disentuh
    // sama sekali (tidak remove/add, tidak re-measure).
    val desiredSet: MutableSet<View> =
        Collections.newSetFromMap(
            IdentityHashMap(desired.size * 2 + 16))
    desiredSet.addAll(desired)
    for (i in messages.childCount - 1 downTo 0) {
        if (!desiredSet.contains(messages.getChildAt(i))) {
            messages.removeViewAt(i)
        }
    }
    for (i in desired.indices) {
        val view = desired[i]
        if (messages.getChildAt(i) !== view) {
            val parent = view.parent
            if (parent != null) {
                (parent as ViewGroup).removeView(view)
            }
            messages.addView(view, i)
        }
    }
    for (view in animateViews) {
        if (view.parent === messages) animateCardIn(view)
    }
    updateChatChrome()
    if (preserveScrollDelta) {
        preserveScrollDelta = false
        chatScroll?.post {
            chatScroll?.scrollTo(0,
                savedScrollY + maxOf(0,
                    (chatMessages?.height ?: 0) - savedHeight))
        }
    } else if (followBottom) {
        scrollChatToBottom(false)
    } else {
        scrollDownPill?.visibility =
            if (entries.isEmpty()) View.GONE else View.VISIBLE
    }
}

internal fun AgentsController.entryView(
    entry: AgentsController.Entry
): View {
    val params = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT)
    // Jarak antar entry jelas (user <-> AI tidak nempel) tapi
    // tetap compact; kind dalam satu giliran AI lebih rapat.
    params.bottomMargin = dp(14)
    when (entry.kind) {
        "user" -> {
            params.topMargin = dp(6)
            params.bottomMargin = dp(16)
            val wrap = LinearLayout(activity)
            wrap.gravity = Gravity.END
            val bubble = text(entry.text, 14.5f,
                color(R.color.text_primary), "sans")
            bubble.background =
                glass(0xCC1B1836.toInt(), 0x407C6CFF, 16)
            bubble.setPadding(dp(12), dp(9), dp(12), dp(9))
            bubble.selectableNoFocus()
            bubble.setLineSpacing(0f, 1.3f)
            val bubbleParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT)
            bubbleParams.leftMargin = dp(44)
            wrap.addView(bubble, bubbleParams)
            wrap.layoutParams = params
            return wrap
        }
        "thought" -> {
            params.bottomMargin = dp(4)
            val box = LinearLayout(activity)
            box.orientation = LinearLayout.VERTICAL
            box.setPadding(dp(2), 0, dp(2), 0)
            val holder = AgentsController.ThoughtHolder()
            val head = LinearLayout(activity)
            head.orientation = LinearLayout.HORIZONTAL
            head.gravity = Gravity.CENTER_VERTICAL
            // Area sentuh full width min 48dp + ripple jelas;
            // view tidak dibangun ulang saat streaming, jadi tap
            // tidak hilang di tengah jalan.
            head.minimumHeight = dp(48)
            head.setPadding(dp(8), dp(6), dp(8), dp(6))
            head.setBackgroundResource(R.drawable.bg_row_ripple)
            head.isClickable = true
            head.isFocusable = true
            head.addView(iconView(R.drawable.ic_brain,
                color(R.color.accent), 17))
            val headLabel = text(thoughtLabel(entry), 13,
                color(R.color.text_muted), "sansm")
            val headParams = LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            headParams.leftMargin = dp(8)
            head.addView(headLabel, headParams)
            val chevron = text(if (entry.expanded) "⌄" else "›", 16,
                color(R.color.text_faint), "sans")
            head.addView(chevron)
            val body = LinearLayout(activity)
            body.orientation = LinearLayout.VERTICAL
            body.visibility =
                if (entry.expanded) View.VISIBLE else View.GONE
            body.setPadding(dp(8), 0, dp(8), dp(10))
            holder.label = headLabel
            holder.chevron = chevron
            holder.body = body
            if (entry.expanded) renderThoughtBody(entry, holder)
            head.setOnClickListener {
                entry.expanded = !entry.expanded
                if (entry.expanded && body.childCount == 0) {
                    renderThoughtBody(entry, holder)
                }
                chevron.text = if (entry.expanded) "⌄" else "›"
                if (entry.expanded) animateExpandIn(body)
                else animateCollapseOut(body)
                if (entry.expanded && stickToBottom) {
                    scrollChatToBottom(false)
                }
            }
            box.addView(head)
            box.addView(body)
            box.tag = holder
            box.layoutParams = params
            return box
        }
        "tool" -> {
            params.bottomMargin = dp(8)
            val card = if (entry.filePath.isEmpty()) {
                toolCard(entry)
            } else {
                fileCard(entry)
            }
            card.layoutParams = params
            return card
        }
        "compaction" -> {
            params.bottomMargin = dp(8)
            val box = LinearLayout(activity)
            box.orientation = LinearLayout.VERTICAL
            box.setPadding(dp(2), 0, dp(2), 0)
            val head = LinearLayout(activity)
            head.orientation = LinearLayout.HORIZONTAL
            head.gravity = Gravity.CENTER_VERTICAL
            head.minimumHeight = dp(36)
            head.addView(iconView(R.drawable.ic_compress,
                color(R.color.accent_2), 17))
            val compacting = "Compacted" != entry.title
                    && "Compaction failed" != entry.title
            var label = if (compacting) {
                "Compacting context…"
            } else if (entry.title.isEmpty()) {
                "Compacted"
            } else {
                entry.title
            }
            if (compacting && entry.detail.isNotEmpty()) {
                label += " · " + entry.detail.length + " chars"
            }
            val headLabel = text(label, 13,
                color(if (compacting) R.color.accent_2
                        else R.color.text_muted), "sansm")
            if (compacting) {
                // Pulse alpha ringan saja, berhenti saat view
                // lepas dari window (selesai/diganti).
                val pulse = android.animation.ObjectAnimator
                    .ofFloat(headLabel, View.ALPHA, 1f, 0.45f)
                pulse.duration = 650
                pulse.repeatMode =
                    android.animation.ValueAnimator.REVERSE
                pulse.repeatCount =
                    android.animation.ValueAnimator.INFINITE
                headLabel.addOnAttachStateChangeListener(
                    object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(
                            v: View) { pulse.start() }
                        override fun onViewDetachedFromWindow(
                            v: View) { pulse.cancel() }
                    })
            }
            val headParams = LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            headParams.leftMargin = dp(8)
            head.addView(headLabel, headParams)
            val chevron = text(if (entry.expanded) "⌄" else "›", 16,
                color(R.color.text_faint), "sans")
            val hasSummary = !compacting && entry.detail.isNotEmpty()
            if (hasSummary) head.addView(chevron)
            box.addView(head)
            if (hasSummary) {
                val body = LinearLayout(activity)
                body.orientation = LinearLayout.VERTICAL
                body.visibility =
                    if (entry.expanded) View.VISIBLE else View.GONE
                body.setPadding(0, 0, 0, dp(10))
                if (entry.expanded) {
                    body.addView(markdownView(entry.detail, 13f,
                        color(R.color.text_muted)))
                }
                head.setOnClickListener {
                    entry.expanded = !entry.expanded
                    if (entry.expanded && body.childCount == 0) {
                        body.addView(markdownView(entry.detail, 13f,
                            color(R.color.text_muted)))
                    }
                    chevron.text = if (entry.expanded) "⌄" else "›"
                    if (entry.expanded) animateExpandIn(body)
                    else animateCollapseOut(body)
                }
                box.addView(body)
            }
            box.layoutParams = params
            return box
        }
        "plan" -> {
            val box = cardBox(R.drawable.bg_card)
            box.addView(text("Plan", 13,
                color(R.color.accent_2), "sansm"))
            val body = text(entry.text, 13.5f,
                color(R.color.text_muted), "sans")
            body.setPadding(0, dp(6), 0, 0)
            body.setLineSpacing(0f, 1.35f)
            box.addView(body)
            box.layoutParams = params
            return box
        }
        "system" -> {
            val view = text(entry.text, 13,
                color(R.color.text_faint), "sans")
            view.setLineSpacing(0f, 1.35f)
            view.selectableNoFocus()
            view.layoutParams = params
            return view
        }
        else -> {
            val row = LinearLayout(activity)
            row.orientation = LinearLayout.HORIZONTAL
            val agent = AgentsController.activeAgent
            if (agent != null) {
                row.addView(agentIconView(agent, 26))
            }
            val body = LinearLayout(activity)
            body.orientation = LinearLayout.VERTICAL
            val holder = AgentEntryHolder()
            holder.body = body
            holder.agentId = agent?.id
            holder.kind = entry.kind
            updateAgentEntryView(entry, holder)
            val viewParams = LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            viewParams.leftMargin = dp(10)
            viewParams.topMargin = dp(4)
            row.addView(body, viewParams)
            row.tag = holder
            row.layoutParams = params
            return row
        }
    }
}
