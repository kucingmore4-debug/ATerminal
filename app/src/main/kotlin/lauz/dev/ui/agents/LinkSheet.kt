package lauz.dev.ui.agents

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import java.util.Locale
import kotlin.math.min
import lauz.dev.R
import lauz.dev.core.json.Json
import lauz.dev.core.markdown.Markdown
import lauz.dev.ui.MainActivity
import lauz.dev.ui.common.BottomSheet
import lauz.dev.ui.showSnackbar

// ---------- link: konfirmasi dulu, jangan lempar ke browser ----------

internal class LinkSpan(
    private val controller: AgentsController,
    private val url: String
) : ClickableSpan() {

    override fun onClick(widget: View) {
        controller.showLinkSheet(url)
    }

    override fun updateDrawState(paint: TextPaint) {
        paint.color = AgentsController.TEAL
        paint.isUnderlineText = true
    }
}

internal fun AgentsController.showLinkSheet(rawUrl: String?) {
    if (rawUrl == null || rawUrl.trim { it <= ' ' }.isEmpty()) return
    val url = rawUrl.trim { it <= ' ' }
    val uri = Uri.parse(url)
    val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: ""
    val web = scheme == "http" || scheme == "https"
    val file = scheme == "file"
    val host = uri.host
    val sheet = BottomSheet(activity, 0.55f)
    val box = sheet.scrollContent(16)
    box.addView(text(
        "Open this link?", 18f, color(R.color.text_primary), "sansm"))
    val big = if (web && !host.isNullOrEmpty()) host
        else if (file) fileNameOf(uri.path ?: url)
        else if (scheme.isEmpty()) url else scheme + "://"
    val hostView = text(big, 17f, color(R.color.accent), "sansm")
    hostView.setPadding(0, dp(12f), 0, 0)
    box.addView(hostView)
    val urlView = text(url, 12.5f, color(R.color.text_muted), "mono")
    urlView.setTextIsSelectable(true)
    urlView.setLineSpacing(0f, 1.35f)
    urlView.setPadding(0, dp(6f), 0, 0)
    box.addView(urlView)
    val explain = if (web)
        "This link opens in your browser, outside ATerminal. " +
            "Check the domain first; don't enter your " +
            "password if you don't recognize it."
        else if (file)
            "This is a file inside your Ubuntu. It opens via preview/" +
                "Files, not in the browser."
        else
            "This link uses the " + scheme + " scheme and will " +
                "open in another app outside ATerminal. " +
                "Check where it leads first."
    val explainView = text(explain, 13.5f, color(R.color.text_muted), "sans")
    explainView.setLineSpacing(0f, 1.4f)
    explainView.setPadding(0, dp(12f), 0, 0)
    box.addView(explainView)
    val open = primaryButton(if (file) "Open file" else "Open in browser")
    open.setOnClickListener {
        sheet.dismiss()
        if (file) {
            openGuestFileLink(uri.path)
        } else {
            try {
                activity.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (e: Exception) {
                activity.showSnackbar("No app can open this link")
            }
        }
    }
    box.addView(open, buttonParams(dp(20f)))
    val copy = secondaryButton("Copy link")
    copy.setOnClickListener {
        val clipboard = activity
            .getSystemService(Context.CLIPBOARD_SERVICE)
            as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("link", url))
        activity.showSnackbar("Link copied")
        sheet.dismiss()
    }
    box.addView(copy, buttonParams(dp(10f)))
    val cancel = secondaryButton("Cancel")
    cancel.setOnClickListener { sheet.dismiss() }
    box.addView(cancel, buttonParams(dp(10f)))
    sheet.show()
}

internal fun AgentsController.openGuestFileLink(guestPath: String?) {
    if (guestPath == null || !guestPath.startsWith("/")) {
        activity.showSnackbar("Invalid file path")
        return
    }
    val path = Uri.decode(guestPath)
    if (path.contains("/../") || path.endsWith("/..")) {
        activity.showSnackbar("Invalid file path")
        return
    }
    try {
        val file = guestFile(path)
        if (file.isFile) {
            val entry = AgentsController.Entry("tool")
            entry.filePath = path
            entry.fileNewText = ""
            entry.hasDiff = false
            showFilePreview(entry)
            return
        }
    } catch (ignored: Exception) {
    }
    openInFiles(path)
}

internal fun AgentsController.span(
    out: SpannableStringBuilder, span: Any, start: Int
) {
    if (out.length > start) {
        out.setSpan(span, start, out.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}

internal fun AgentsController.appendSegments(
    out: SpannableStringBuilder, segments: List<Markdown.Segment>
) {
    for (segment in segments) {
        val start = out.length
        val image = segment.text.startsWith("🖼")
        out.append(segment.text)
        if (image) {
            val icon = activity.getDrawable(R.drawable.ic_image)
            if (icon != null) {
                icon.setTint(color(R.color.accent))
                val size = dp(17f)
                icon.setBounds(0, 0, size, size)
                out.setSpan(
                    ImageSpan(icon, ImageSpan.ALIGN_CENTER),
                    start, start + "🖼".length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        if (out.length == start) continue
        if ((segment.style and Markdown.BOLD) != 0 &&
            (segment.style and Markdown.ITALIC) != 0) {
            span(out, StyleSpan(Typeface.BOLD_ITALIC), start)
        } else if ((segment.style and Markdown.BOLD) != 0) {
            span(out, StyleSpan(Typeface.BOLD), start)
        } else if ((segment.style and Markdown.ITALIC) != 0) {
            span(out, StyleSpan(Typeface.ITALIC), start)
        }
        if ((segment.style and Markdown.STRIKE) != 0) {
            span(out, StrikethroughSpan(), start)
        }
        if ((segment.style and Markdown.CODE) != 0) {
            span(out, TypefaceSpan("monospace"), start)
            span(out, ForegroundColorSpan(0xFF7DCFFF.toInt()), start)
            span(out, RelativeSizeSpan(0.95f), start)
        }
        val link = segment.link
        if (!link.isNullOrEmpty()) {
            span(out, LinkSpan(this, link), start)
        }
    }
}

internal class SlashCommand(
    val name: String,
    val description: String,
    val hint: String
)

internal fun AgentsController.slashCommands(): List<SlashCommand> {
    val out = ArrayList<SlashCommand>()
    val seen = HashSet<String>()
    val commands = AgentsController.availableCommands
    if (commands != null) {
        for (item in commands) {
            val command = Json.obj(item) ?: continue
            val name = (Json.str(command, "name", "") ?: "")
                .replace("/", "")
            if (name.isEmpty() || !seen.add(name)) continue
            val input = Json.obj(command["input"])
            out.add(SlashCommand(
                name,
                Json.str(command, "description", "") ?: "",
                if (input == null) ""
                else Json.str(input, "hint", "") ?: ""))
        }
    }
    val active = AgentsController.activeAgent
    if (active != null && active.id == "opencode") {
        addSlash(out, seen, "compact",
            "Compact the session so context doesn't fill up", "")
    }
    addSlash(out, seen, "new", "Start a new session", "")
    addSlash(out, seen, "models", "Change the model in use", "")
    addSlash(out, seen, "sessions",
        "View and continue previous sessions", "")
    addSlash(out, seen, "workspace",
        "Change the agent's working folder", "")
    addSlash(out, seen, "login", "Log the agent in via terminal", "")
    addSlash(out, seen, "help", "View all slash commands", "")
    return out
}

internal fun AgentsController.addSlash(
    out: MutableList<SlashCommand>, seen: MutableSet<String>,
    name: String, description: String, hint: String
) {
    if (seen.add(name)) out.add(SlashCommand(name, description, hint))
}

internal fun AgentsController.updateSlashSuggestions() {
    val suggestions = slashSuggestions ?: return
    val composerField = composer ?: return
    val scroll = slashScroll ?: return
    val value = composerField.text.toString()
    var query: String? = null
    if (value.startsWith("/") && !value.contains(" ") &&
        !value.contains("\n")) {
        query = value.substring(1).lowercase(Locale.ROOT)
    }
    if (query == null) {
        // Jalur ketik biasa: jangan bongkar view / relayout
        // tiap huruf, cukup sembunyikan bila sedang tampil.
        if (scroll.visibility != View.GONE) {
            scroll.visibility = View.GONE
            suggestions.removeAllViews()
        }
        return
    }
    suggestions.removeAllViews()
    var shown = 0
    for (command in slashCommands()) {
        if (!command.name.lowercase(Locale.ROOT).contains(query)) {
            continue
        }
        shown++
        val row = LinearLayout(activity)
        row.orientation = LinearLayout.VERTICAL
        row.setBackgroundResource(R.drawable.bg_row_ripple)
        row.isClickable = true
        row.isFocusable = true
        row.setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        val title = "/" + command.name +
            if (command.hint.isEmpty()) "" else "  " + command.hint
        row.addView(text(title, 15f, 0xFFB9AFFF.toInt(), "sansm"))
        if (command.description.isNotEmpty()) {
            val sub = text(
                command.description, 12.5f,
                color(R.color.text_muted), "sans")
            sub.setPadding(0, dp(2f), 0, 0)
            row.addView(sub)
        }
        row.setOnClickListener {
            composerField.setText("/" + command.name + " ")
            composerField.setSelection(composerField.text.length)
            composerField.requestFocus()
        }
        suggestions.addView(row)
    }
    scroll.visibility = if (shown == 0) View.GONE else View.VISIBLE
    val params: ViewGroup.LayoutParams = scroll.layoutParams
    params.height = min(dp(56f) * shown, dp(252f))
    scroll.layoutParams = params
}

internal fun AgentsController.handleLocalCommand(prompt: String): Boolean {
    val command = prompt.trim { it <= ' ' }.lowercase(Locale.ROOT)
    when (command) {
        "/new", "/clear" -> {
            restartChat()
            return true
        }
        "/models", "/model" -> {
            showModelPicker()
            return true
        }
        "/sessions", "/resume" -> {
            showSessions()
            return true
        }
        "/workspace" -> {
            showWorkspacePicker()
            return true
        }
        "/login" -> {
            val active = AgentsController.activeAgent
            if (active != null && active.loginCommand.isNotEmpty()) {
                openAgentLogin(active)
            }
            return true
        }
        "/help" -> {
            val help = StringBuilder("Slash command:\n")
            for (item in slashCommands()) {
                help.append("/").append(item.name)
                if (item.description.isNotEmpty()) {
                    help.append(" — ").append(item.description)
                }
                help.append("\n")
            }
            addSystemEntry(help.toString().trim { it <= ' ' })
            renderChat()
            return true
        }
        else -> return false
    }
}
