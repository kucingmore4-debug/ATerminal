package lauz.dev.ui.agents

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import lauz.dev.R
import lauz.dev.core.json.Json

internal class ToolCardHolder {
    internal var icon: TextView? = null
    internal var title: TextView? = null
    internal var chevron: TextView? = null
    internal var body: TextView? = null
    internal var titleText: String? = null
    internal var iconText: String? = null
    internal var chevronText: String? = null
    internal var expandedState: Boolean? = null
    internal var renderedDetail: String? = null
}

internal class FileCardHolder {
    internal var icon: ImageView? = null
    internal var name: TextView? = null
    internal var badge: TextView? = null
    internal var plus: TextView? = null
    internal var minus: TextView? = null
    internal var path: String? = null
    internal var created: Boolean? = null
    internal var oldText: String? = null
    internal var newText: String? = null
    internal var added = -1
    internal var removed = -1
}

/** Detail tool sangat panjang ditampilkan kepala+ekor saja saat
 *  dibuka; TextView selectable raksasa mahal di-measure. */
internal fun cappedToolDetail(detail: String): String {
    if (detail.length <= 24000) return detail
    return detail.substring(0, 12000) +
        "\n… (truncated, " + detail.length + " chars) …\n" +
        detail.substring(detail.length - 12000)
}

/** Perbarui kartu tool di tempat: status/judul/detail berubah
 *  saat streaming tidak membangun ulang view (tidak flicker,
 *  seleksi & posisi expand tidak hilang). Isi body hanya
 *  disentuh bila sedang dibuka dan detailnya berubah. */
internal fun AgentsController.updateToolCard(
    entry: AgentsController.Entry, holder: ToolCardHolder
) {
    val icon = when (entry.status) {
        "completed" -> "✓"
        "failed" -> "✕"
        "in_progress" -> "◐"
        else -> "○"
    }
    if (holder.iconText != icon) {
        holder.iconText = icon
        holder.icon?.text = icon
        holder.icon?.setTextColor(when (entry.status) {
            "failed" -> 0xFFF87171.toInt()
            "completed" -> 0xFF4ADE80.toInt()
            else -> color(R.color.text_muted)
        })
    }
    if (holder.titleText != entry.title) {
        holder.titleText = entry.title
        holder.title?.text = entry.title
    }
    val hasDetail = entry.detail.isNotEmpty()
    holder.chevron?.visibility =
        if (hasDetail) View.VISIBLE else View.GONE
    val chevronText = if (entry.expanded) "⌄" else "›"
    if (holder.chevronText != chevronText) {
        holder.chevronText = chevronText
        holder.chevron?.text = chevronText
    }
    if (holder.expandedState != entry.expanded) {
        holder.expandedState = entry.expanded
        holder.title?.maxLines = if (entry.expanded) 3 else 1
    }
    val body = holder.body ?: return
    if (entry.expanded && hasDetail) {
        if (holder.renderedDetail !== entry.detail) {
            holder.renderedDetail = entry.detail
            body.text = cappedToolDetail(entry.detail)
        }
        body.visibility = View.VISIBLE
    } else if (body.visibility != View.GONE) {
        animateCollapseOut(body)
    }
}

internal fun AgentsController.toolCard(
    entry: AgentsController.Entry
): View {
    val box = cardBox(R.drawable.bg_card)
    box.setPadding(dp(12), dp(8), dp(12), dp(8))
    val holder = ToolCardHolder()
    val head = LinearLayout(activity)
    head.orientation = LinearLayout.HORIZONTAL
    head.gravity = Gravity.CENTER_VERTICAL
    head.minimumHeight = dp(32)
    val icon = text("", 13, color(R.color.text_muted), "sansm")
    holder.icon = icon
    head.addView(icon)
    val title = text("", 13, color(R.color.text_primary), "mono")
    title.ellipsize = TextUtils.TruncateAt.END
    holder.title = title
    val titleParams = LinearLayout.LayoutParams(
        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    titleParams.leftMargin = dp(8)
    head.addView(title, titleParams)
    val chevron = text("›", 16, color(R.color.text_faint), "sans")
    holder.chevron = chevron
    head.addView(chevron)
    box.addView(head)
    val body = text("", 11.5f, color(R.color.text_muted), "mono")
    body.setPadding(dp(21), dp(6), 0, dp(4))
    body.selectableNoFocus()
    body.visibility = View.GONE
    holder.body = body
    box.addView(body)
    head.setOnClickListener {
        if (entry.detail.isEmpty()) return@setOnClickListener
        entry.expanded = !entry.expanded
        updateToolCard(entry, holder)
        if (entry.expanded) animateExpandIn(body)
    }
    box.tag = holder
    updateToolCard(entry, holder)
    return box
}

/** +N -M dari diff entry; {0,0} bila tidak ada diff. */
internal fun AgentsController.diffCounts(
    entry: AgentsController.Entry
): IntArray {
    // Hitung baris tanpa split(): split mengalokasi array +
    // substring semua baris file tiap render.
    var added = 0
    var removed = 0
    val oldText = entry.fileOldText
    if (!oldText.isNullOrEmpty()) {
        removed = 1
        for (c in oldText) if (c == '\n') removed++
    }
    if (entry.fileNewText.isNotEmpty()) {
        added = 1
        for (c in entry.fileNewText) if (c == '\n') added++
    }
    return intArrayOf(added, removed)
}

internal fun AgentsController.fileNameOf(path: String): String {
    val slash = path.lastIndexOf('/')
    return if (slash >= 0) path.substring(slash + 1) else path
}

internal fun AgentsController.fileDirOf(path: String): String {
    val slash = path.lastIndexOf('/')
    return if (slash > 0) path.substring(0, slash) else "/"
}

/**
 * Icon file-type Material Icon Theme (MIT, PKief/vscode-material-
 * icon-theme), PNG di res/drawable-nodpi/ft_*.png.
 */
internal fun AgentsController.fileIconRes(path: String): Int {
    val name = fileNameOf(path).lowercase(Locale.ROOT)
    val folder = path.endsWith("/")
    if (folder) return R.drawable.ft_folder
    when (name) {
        "dockerfile", "docker-compose.yml",
        "docker-compose.yaml", ".dockerignore" ->
            return R.drawable.ft_docker
        "makefile", "gnumakefile", "cmakelists.txt" ->
            return if (name.startsWith("cmake")) {
                R.drawable.ft_cmake
            } else {
                R.drawable.ft_makefile
            }
        ".gitignore", ".gitattributes", ".gitmodules" ->
            return R.drawable.ft_git
        ".env", ".env.local", ".env.example" ->
            return R.drawable.ft_tune
        "package.json", "package-lock.json",
        "tsconfig.json", "composer.json" ->
            return R.drawable.ft_json
        "build.gradle", "settings.gradle",
        "build.gradle.kts", "settings.gradle.kts",
        "gradle.properties", "gradlew" ->
            return R.drawable.ft_gradle
        "cargo.toml", "cargo.lock" ->
            return R.drawable.ft_rust
        "go.mod", "go.sum" ->
            return R.drawable.ft_go
        "readme.md", "readme", "changelog.md" ->
            return R.drawable.ft_markdown
        "license", "license.txt", "license.md", "copying" ->
            return R.drawable.ft_license
        ".bashrc", ".zshrc", ".profile", ".bash_profile" ->
            return R.drawable.ft_console
    }
    val dot = name.lastIndexOf('.')
    val ext = if (dot > 0) name.substring(dot + 1) else ""
    return when (ext) {
        "md", "markdown", "mdx" -> R.drawable.ft_markdown
        "cpp", "cc", "cxx", "c++" -> R.drawable.ft_cpp
        "c" -> R.drawable.ft_c
        "h" -> R.drawable.ft_h
        "hpp", "hh", "hxx" -> R.drawable.ft_hpp
        "cs" -> R.drawable.ft_csharp
        "java", "class", "jar" -> R.drawable.ft_java
        "kt", "kts" -> R.drawable.ft_kotlin
        "py", "pyw", "ipynb" -> R.drawable.ft_python
        "js", "mjs", "cjs" -> R.drawable.ft_javascript
        "ts", "mts", "cts" -> R.drawable.ft_typescript
        "jsx" -> R.drawable.ft_react
        "tsx" -> R.drawable.ft_react_ts
        "json", "jsonc", "json5" -> R.drawable.ft_json
        "html", "htm" -> R.drawable.ft_html
        "css" -> R.drawable.ft_css
        "scss", "sass", "less" -> R.drawable.ft_sass
        "xml", "xaml", "plist" -> R.drawable.ft_xml
        "yml", "yaml" -> R.drawable.ft_yaml
        "toml" -> R.drawable.ft_toml
        "ini", "cfg", "conf", "properties" -> R.drawable.ft_settings
        "sh", "bash", "zsh", "fish" -> R.drawable.ft_console
        "ps1", "psm1" -> R.drawable.ft_powershell
        "txt", "text", "rtf" -> R.drawable.ft_document
        "png", "jpg", "jpeg", "gif",
        "webp", "bmp", "ico", "avif" -> R.drawable.ft_image
        "svg" -> R.drawable.ft_svg
        "pdf" -> R.drawable.ft_pdf
        "zip", "tar", "gz", "tgz", "bz2",
        "xz", "7z", "rar", "zst" -> R.drawable.ft_zip
        "mp3", "wav", "ogg", "flac", "m4a" -> R.drawable.ft_audio
        "mp4", "mkv", "webm", "mov", "avi" -> R.drawable.ft_video
        "apk", "aab" -> R.drawable.ft_android
        "so", "o", "a", "dylib", "ko" -> R.drawable.ft_dll
        "exe", "msi", "bin", "elf" -> R.drawable.ft_exe
        "dll" -> R.drawable.ft_dll
        "gradle" -> R.drawable.ft_gradle
        "cmake" -> R.drawable.ft_cmake
        "sql", "db", "sqlite" -> R.drawable.ft_database
        "rs" -> R.drawable.ft_rust
        "go" -> R.drawable.ft_go
        "php" -> R.drawable.ft_php
        "rb", "erb" -> R.drawable.ft_ruby
        "swift" -> R.drawable.ft_swift
        "lua" -> R.drawable.ft_lua
        "pl", "pm" -> R.drawable.ft_perl
        "r" -> R.drawable.ft_r
        "dart" -> R.drawable.ft_dart
        "vue" -> R.drawable.ft_vue
        "lock" -> R.drawable.ft_lock
        "log" -> R.drawable.ft_log
        "csv", "tsv" -> R.drawable.ft_table
        "ttf", "otf", "woff", "woff2" -> R.drawable.ft_font
        "pem", "crt", "cer", "der" -> R.drawable.ft_certificate
        "key", "keystore", "jks" -> R.drawable.ft_key
        "env" -> R.drawable.ft_tune
        else -> R.drawable.ft_document
    }
}

/** Icon file asli (Material Icon Theme) ukuran sizeDp. */
internal fun AgentsController.fileIconView(
    path: String, sizeDp: Int
): View {
    val icon = ImageView(activity)
    icon.setImageResource(fileIconRes(path))
    icon.scaleType = ImageView.ScaleType.FIT_CENTER
    val pad = dp(maxOf(2, sizeDp / 10))
    icon.setPadding(pad, pad, pad, pad)
    icon.setBackgroundResource(R.drawable.bg_code)
    icon.layoutParams = LinearLayout.LayoutParams(
        dp(sizeDp), dp(sizeDp))
    return icon
}

internal fun AgentsController.badge(
    label: String, created: Boolean
): TextView {
    val badge = text(label, 11.5f,
        if (created) color(R.color.accent_2) else 0xFFB9AFFF.toInt(),
        "sansm")
    badge.background = glassPill(created)
    badge.setPadding(dp(9), dp(3), dp(9), dp(3))
    return badge
}

internal fun AgentsController.addPlusMinus(
    row: LinearLayout, entry: AgentsController.Entry
) {
    val counts = diffCounts(entry)
    if (counts[0] > 0) {
        val plus = text("+" + counts[0], 13.5f,
            0xFF4ADE80.toInt(), "sansm")
        row.addView(plus)
    }
    if (counts[1] > 0) {
        val minus = text("-" + counts[1], 13.5f,
            0xFFF87171.toInt(), "sansm")
        val minusParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        minusParams.leftMargin = dp(8)
        row.addView(minus, minusParams)
    }
}

/** Perbarui kartu file di tempat; hanya bagian yang berubah
 *  disentuh. Hitung +N/-M hanya bila teks diff berganti. */
internal fun AgentsController.updateFileCard(
    entry: AgentsController.Entry, holder: FileCardHolder
) {
    if (holder.path != entry.filePath) {
        holder.path = entry.filePath
        holder.icon?.setImageResource(fileIconRes(entry.filePath))
        holder.name?.text = fileNameOf(entry.filePath)
    }
    if (holder.created != entry.fileCreated) {
        holder.created = entry.fileCreated
        val badge = holder.badge
        if (badge != null) {
            badge.text = if (entry.fileCreated) "Created" else "Edited"
            badge.setTextColor(if (entry.fileCreated) {
                color(R.color.accent_2)
            } else {
                0xFFB9AFFF.toInt()
            })
            badge.background = glassPill(entry.fileCreated)
        }
    }
    if (holder.oldText !== entry.fileOldText ||
        holder.newText !== entry.fileNewText) {
        holder.oldText = entry.fileOldText
        holder.newText = entry.fileNewText
        val counts = diffCounts(entry)
        if (holder.added != counts[0]) {
            holder.added = counts[0]
            val plus = holder.plus
            if (plus != null) {
                plus.text = "+" + counts[0]
                plus.visibility =
                    if (counts[0] > 0) View.VISIBLE else View.GONE
            }
        }
        if (holder.removed != counts[1]) {
            holder.removed = counts[1]
            val minus = holder.minus
            if (minus != null) {
                minus.text = "-" + counts[1]
                minus.visibility =
                    if (counts[1] > 0) View.VISIBLE else View.GONE
            }
        }
    }
}

/** Baris file dibuat/diedit, ringkas; tap membuka preview. */
internal fun AgentsController.fileCard(
    entry: AgentsController.Entry
): View {
    val box = LinearLayout(activity)
    box.orientation = LinearLayout.HORIZONTAL
    box.gravity = Gravity.CENTER_VERTICAL
    box.background = glassRipple(false)
    box.setPadding(dp(10), dp(8), dp(12), dp(8))
    box.minimumHeight = dp(48)
    val holder = FileCardHolder()
    val icon = fileIconView(entry.filePath, 30) as ImageView
    holder.icon = icon
    box.addView(icon)
    val name = text("", 14, color(R.color.text_primary), "sansm")
    name.maxLines = 1
    name.ellipsize = TextUtils.TruncateAt.MIDDLE
    holder.name = name
    val nameParams = LinearLayout.LayoutParams(
        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    nameParams.leftMargin = dp(10)
    nameParams.rightMargin = dp(8)
    box.addView(name, nameParams)
    val badge = badge("Edited", false)
    holder.badge = badge
    holder.created = false
    box.addView(badge)
    val plus = text("", 13.5f, 0xFF4ADE80.toInt(), "sansm")
    plus.visibility = View.GONE
    holder.plus = plus
    val plusParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT)
    plusParams.leftMargin = dp(8)
    box.addView(plus, plusParams)
    val minus = text("", 13.5f, 0xFFF87171.toInt(), "sansm")
    minus.visibility = View.GONE
    holder.minus = minus
    val minusParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT)
    minusParams.leftMargin = dp(8)
    box.addView(minus, minusParams)
    val chevron = text("›", 16, color(R.color.text_faint), "sans")
    val chevronParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT)
    chevronParams.leftMargin = dp(8)
    box.addView(chevron, chevronParams)
    box.setOnClickListener { showFilePreview(entry) }
    box.tag = holder
    updateFileCard(entry, holder)
    return box
}

/** Cuplikan diff berwarna, maks maxLines baris. */
internal fun AgentsController.diffSnippet(
    entry: AgentsController.Entry, maxLines: Int
): CharSequence {
    val out = SpannableStringBuilder()
    var shown = 0
    // Iterasi baris seperlunya saja; split() menyalin semua
    // baris walau yang ditampilkan hanya maxLines pertama.
    fun appendLines(text: String, prefix: String,
        fg: Int, bg: Int, headingContext: Boolean) {
        var pos = 0
        while (shown < maxLines && pos <= text.length) {
            var lineEnd = text.indexOf('\n', pos)
            if (lineEnd < 0) lineEnd = text.length
            val line = text.substring(pos, lineEnd)
            val context = headingContext &&
                line.trim().startsWith("#")
            appendDiffLine(out, prefix + line,
                if (context) 0xFF38E1C6.toInt() else fg, bg)
            shown++
            if (lineEnd >= text.length) break
            pos = lineEnd + 1
        }
    }
    val oldText = entry.fileOldText
    if (!oldText.isNullOrEmpty()) {
        appendLines(oldText, "- ", 0xFFF87171.toInt(),
            0xCC1A0A0E.toInt(), false)
    }
    if (entry.fileNewText.isNotEmpty()) {
        appendLines(entry.fileNewText, "+ ", 0xFFA7F3C9.toInt(),
            0xCC071A14.toInt(), entry.fileCreated)
    }
    return out
}

internal fun AgentsController.appendDiffLine(
    out: SpannableStringBuilder, line: String, fg: Int, bg: Int
) {
    if (out.isNotEmpty()) out.append('\n')
    val start = out.length
    out.append(line)
    out.setSpan(ForegroundColorSpan(fg), start, out.length,
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    out.setSpan(BackgroundColorSpan(bg), start, out.length,
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
}

internal fun AgentsController.cardBox(background: Int): LinearLayout {
    val box = LinearLayout(activity)
    box.orientation = LinearLayout.VERTICAL
    box.background = glass(AgentsController.GLASS,
        if (background == R.drawable.bg_permission) {
            0x667C6CFF
        } else {
            AgentsController.GLASS_BORDER
        }, 16)
    box.setPadding(dp(12), dp(10), dp(12), dp(10))
    return box
}

internal fun AgentsController.permissionView(
    permission: AgentsController.Permission
): View {
    val box = cardBox(R.drawable.bg_permission)
    val toolCall = Json.obj(permission.params, "toolCall")
    val title = if (toolCall == null) {
        "Agent is asking for permission"
    } else {
        Json.str(toolCall, "title", "Agent is asking for permission")
            ?: "Agent is asking for permission"
    }
    val titleRow = LinearLayout(activity)
    titleRow.orientation = LinearLayout.HORIZONTAL
    titleRow.gravity = Gravity.CENTER_VERTICAL
    titleRow.addView(iconView(R.drawable.ic_shield,
        color(R.color.accent), 19))
    val titleText = text(title, 14.5f,
        color(R.color.text_primary), "sansm")
    titleText.setPadding(dp(8), 0, 0, 0)
    titleRow.addView(titleText)
    box.addView(titleRow)
    val childTitle = childSessionTitle(toolCall)
    if (childTitle.isNotEmpty()) {
        val child = text("Sub-agent: " + childTitle, 12,
            color(R.color.text_faint), "sansm")
        child.setPadding(0, dp(4), 0, 0)
        box.addView(child)
    }
    if (toolCall != null) {
        val content = Json.arr(toolCall, "content")
        var shownDiff = false
        if (content != null) {
            for (item in content) {
                val block = Json.obj(item)
                if (block == null
                        || "diff" != Json.str(block, "type", "")) {
                    continue
                }
                shownDiff = true
                val diffEntry = AgentsController.Entry("tool")
                diffEntry.filePath = Json.str(block, "path", "") ?: ""
                diffEntry.fileOldText = Json.str(block, "oldText", null)
                diffEntry.fileNewText =
                    Json.str(block, "newText", "") ?: ""
                diffEntry.hasDiff = true
                val head = text(fileNameOf(diffEntry.filePath) +
                        "  —  view diff ›", 12.5f,
                    color(R.color.accent), "sansm")
                head.setPadding(0, dp(10), 0, 0)
                val body = text("", 11.5f,
                    color(R.color.text_muted), "mono")
                var diffBuilt = false
                body.setBackgroundResource(R.drawable.bg_code)
                body.setPadding(dp(10), dp(8), dp(10), dp(8))
                body.selectableNoFocus()
                body.visibility = View.GONE
                val bodyParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT)
                bodyParams.topMargin = dp(6)
                head.setOnClickListener {
                    val show = body.visibility != View.VISIBLE
                    if (show && !diffBuilt) {
                        diffBuilt = true
                        body.text = diffSnippet(diffEntry, 40)
                    }
                    if (show) animateExpandIn(body)
                    else animateCollapseOut(body)
                    head.text = fileNameOf(diffEntry.filePath) +
                            (if (show) {
                                "  —  hide diff ⌄"
                            } else {
                                "  —  view diff ›"
                            })
                }
                box.addView(head)
                box.addView(body, bodyParams)
            }
        }
        val rawInput = toolCall["rawInput"]
        if (!shownDiff && rawInput != null) {
            var detail = if (rawInput is String) {
                rawInput
            } else {
                Json.stringify(rawInput)
            }
            if (detail.length > 600) {
                detail = detail.substring(0, 600) + "…"
            }
            val body = text(detail, 11.5f,
                color(R.color.text_muted), "mono")
            body.setPadding(0, dp(8), 0, 0)
            box.addView(body)
        }
    }
    val buttons = LinearLayout(activity)
    buttons.orientation = LinearLayout.HORIZONTAL
    val buttonsParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT)
    buttonsParams.topMargin = dp(8)
    val options = permission.options
    if (options != null) {
        for (item in options) {
            val option = Json.obj(item) ?: continue
            val optionId = Json.str(option, "optionId", "") ?: ""
            val name = Json.str(option, "name", optionId) ?: optionId
            val kind = Json.str(option, "kind", "") ?: ""
            val button = if (kind.startsWith("allow")) {
                primaryButton(name)
            } else {
                secondaryButton(name)
            }
            val buttonParams =
                LinearLayout.LayoutParams(0, dp(46), 1f)
            if (buttons.childCount > 0) buttonParams.leftMargin = dp(8)
            button.setOnClickListener {
                resolvePermission(optionId, false)
            }
            buttons.addView(button, buttonParams)
        }
    }
    box.addView(buttons, buttonsParams)
    val params = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT)
    params.bottomMargin = dp(8)
    box.layoutParams = params
    return box
}
