package lauz.dev.ui.agents

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import lauz.dev.R
import lauz.dev.data.acp.AgentCatalog
import lauz.dev.data.rootfs.ProotLauncher
import lauz.dev.data.rootfs.RootfsInstaller
import lauz.dev.ui.common.BottomSheet
import lauz.dev.ui.openTerminal
import lauz.dev.ui.showSnackbar

// ---------- daftar agent ----------

/** Icon resmi agent dari situsnya; 0 untuk custom (pakai inisial). */
internal fun AgentsController.agentIconRes(agent: AgentCatalog.Agent?): Int {
    if (agent == null) return 0
    return when (agent.id) {
        "opencode" -> R.drawable.agent_opencode
        "claude" -> R.drawable.agent_claude
        "codex" -> R.drawable.agent_codex
        "kiro" -> R.drawable.agent_kiro
        "copilot" -> R.drawable.agent_copilot
        "antigravity" -> R.drawable.agent_antigravity
        else -> R.drawable.ic_bot
    }
}

/** Tile icon agent ukuran sizeDp; custom agent jadi inisial. */
internal fun AgentsController.agentIconView(
    agent: AgentCatalog.Agent, sizeDp: Int
): View {
    val res = agentIconRes(agent)
    if (res != 0) {
        val icon = ImageView(activity)
        icon.setImageResource(res)
        if (res == R.drawable.ic_bot) {
            icon.setColorFilter(color(R.color.accent_2))
            icon.setBackgroundResource(R.drawable.bg_icon_circle)
            icon.setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        icon.scaleType = ImageView.ScaleType.FIT_CENTER
        icon.layoutParams = LinearLayout.LayoutParams(
            dp(sizeDp.toFloat()), dp(sizeDp.toFloat()))
        return icon
    }
    val initial = text(
        if (agent.name.isEmpty()) "?"
        else agent.name.substring(0, 1).uppercase(Locale.getDefault()),
        sizeDp * 0.42f, color(R.color.accent_2), "sansm")
    initial.gravity = Gravity.CENTER
    initial.setBackgroundResource(R.drawable.bg_icon_circle)
    initial.layoutParams = LinearLayout.LayoutParams(
        dp(sizeDp.toFloat()), dp(sizeDp.toFloat()))
    return initial
}

/**
 * Icon provider/model asli (LobeHub). Prioritas segmen terakhir:
 * id "openrouter/liquid/lfm-3" adalah model Liquid, bukan
 * OpenRouter; prefix gateway (openrouter, oc, provider custom)
 * bukan penentu. Hanya dua segmen terakhir yang dicek, jadi
 * "openrouter/particle-ai/particle-1" tidak dikenal dan jatuh
 * ke avatar huruf P, sedangkan "openrouter/auto" tetap
 * OpenRouter karena memang model gateway-nya.
 */
private val modelIconCache = HashMap<String, Int>()

internal fun AgentsController.modelIconRes(text: String?): Int {
    val key = text?.trim()?.lowercase(Locale.ROOT).orEmpty()
    modelIconCache[key]?.let { return it }
    var found = 0
    for (name in modelIconCandidates(text)) {
        val res = activity.resources.getIdentifier(
            "mdl_" + name, "drawable", activity.packageName)
        if (res != 0) { found = res; break }
    }
    if (modelIconCache.size > 512) modelIconCache.clear()
    modelIconCache[key] = found
    return found
}

/** Nama icon kandidat berurutan prioritas, murni untuk unit test. */
internal fun modelIconCandidates(text: String?): List<String> {
    if (text == null) return emptyList()
    val t = text.trim().lowercase(Locale.ROOT)
    if (t.isEmpty()) return emptyList()
    val first = t.split(Regex("\\s+"))[0]
    if (!first.contains("/")) {
        return matchModelKeywordCandidates(t)
    }
    val out = ArrayList<String>()
    val segments = first.split("/")
    for (i in segments.size - 1 downTo maxOf(0, segments.size - 2)) {
        var segment = segments[i]
        val colon = segment.indexOf(':')
        if (colon > 0) segment = segment.substring(0, colon)
        out.addAll(matchModelKeywordCandidates(segment))
    }
    return out
}

private val MODEL_KEYWORDS: Array<Array<String>> = arrayOf(
        arrayOf("claude", "claude"), arrayOf("anthropic", "anthropic"), arrayOf("gpt", "openai"),
        arrayOf("chatgpt", "openai"), arrayOf("openai", "openai"), arrayOf("o1-", "openai"),
        arrayOf("o3-", "openai"), arrayOf("o4-", "openai"), arrayOf("codex", "openai"),
        arrayOf("gemini", "gemini"), arrayOf("gemma", "gemma"), arrayOf("google", "google"),
        arrayOf("deepseek", "deepseek"), arrayOf("qwen", "qwen"), arrayOf("qwq", "qwen"),
        arrayOf("alibaba", "alibaba"), arrayOf("dashscope", "alibaba"), arrayOf("ollama", "ollama"),
        arrayOf("llama", "meta"), arrayOf("meta-", "meta"), arrayOf("meta=", "meta"),
        arrayOf("muse-", "muse"), arrayOf("muse=", "muse"), arrayOf("muse ", "muse"),
        arrayOf("mistral", "mistral"), arrayOf("mixtral", "mistral"), arrayOf("codestral", "mistral"),
        arrayOf("ministral", "mistral"), arrayOf("grok", "grok"), arrayOf("xai", "xai"),
        arrayOf("x-ai", "xai"), arrayOf("kimi", "kimi"), arrayOf("moonshot", "moonshot"),
        arrayOf("chatglm", "chatglm"), arrayOf("glmv", "glmv"), arrayOf("glm", "zai"),
        arrayOf("codegeex", "codegeex"), arrayOf("cogview", "cogview"), arrayOf("zhipu", "zhipu"),
        arrayOf("zai", "zai"), arrayOf("z-ai", "zai"), arrayOf("minimax", "minimax"),
        arrayOf("abab", "minimax"), arrayOf("command", "commanda"), arrayOf("cohere", "cohere"),
        arrayOf("perplexity", "perplexity"), arrayOf("sonar", "perplexity"), arrayOf("phi-", "microsoft"),
        arrayOf("phi=", "microsoft"), arrayOf("microsoft", "microsoft"), arrayOf("azure", "azure"),
        arrayOf("nemotron", "nvidia"), arrayOf("nvidia", "nvidia"), arrayOf("jamba", "ai21"),
        arrayOf("ai21", "ai21"), arrayOf("ernie", "wenxin"), arrayOf("wenxin", "wenxin"),
        arrayOf("baidu", "baidu"), arrayOf("doubao", "doubao"), arrayOf("bytedance", "bytedance"),
        arrayOf("hunyuan", "hunyuan"), arrayOf("hy4", "hunyuan"), arrayOf("hy3", "hunyuan"),
        arrayOf("tencent", "tencent"), arrayOf("stepfun", "stepfun"), arrayOf("step-", "stepfun"),
        arrayOf("yi-", "yi"), arrayOf("01-ai", "yi"), arrayOf("01ai", "yi"),
        arrayOf("reka", "reka"), arrayOf("copilot", "copilot"), arrayOf("github", "github"),
        arrayOf("luminous", "alephalpha"), arrayOf("hermes", "nous"), arrayOf("nous", "nous"),
        arrayOf("lfm", "liquid"), arrayOf("liquid", "liquid"), arrayOf("arcee", "arcee"),
        arrayOf("trinity", "arcee"), arrayOf("solar", "upstage"), arrayOf("upstage", "upstage"),
        arrayOf("internlm", "internlm"), arrayOf("mimo", "xiaomimimo"), arrayOf("xiaomi", "xiaomimimo"),
        arrayOf("sakana", "sakana"), arrayOf("fugu", "sakana"), arrayOf("morph", "morph"),
        arrayOf("aionlabs", "aionlabs"), arrayOf("aion-", "aionlabs"), arrayOf("baichuan", "baichuan"),
        arrayOf("dbrx", "dbrx"), arrayOf("databricks", "dbrx"), arrayOf("dolphin", "dolphin"),
        arrayOf("cognitivecomputations", "dolphin"), arrayOf("essentialai", "essentialai"), arrayOf("rnj-", "essentialai"),
        arrayOf("granite", "ibm"), arrayOf("ibm", "ibm"), arrayOf("mercury", "inception"),
        arrayOf("inception", "inception"), arrayOf("kwaipilot", "kwaipilot"), arrayOf("kwai", "kwaipilot"),
        arrayOf("longcat", "longcat"), arrayOf("meituan", "longcat"), arrayOf("openchat", "openchat"),
        arrayOf("poolside", "poolside"), arrayOf("laguna", "poolside"), arrayOf("reflection", "reflection"),
        arrayOf("relace", "relace"), arrayOf("sensenova", "sensenova"), arrayOf("sensetime", "sensenova"),
        arrayOf("arctic", "snowflake"), arrayOf("snowflake", "snowflake"), arrayOf("iflytek", "spark"),
        arrayOf("spark-", "spark"), arrayOf("falcon", "tii"), arrayOf("tii", "tii"),
        arrayOf("olmo", "ai2"), arrayOf("allenai", "ai2"), arrayOf("ai2", "ai2"),
        arrayOf("aleph", "alephalpha"), arrayOf("^aya-", "aya"), arrayOf("aya=", "aya"),
        arrayOf("cogito", "deepcogito"), arrayOf("deepcogito", "deepcogito"), arrayOf("hailuo", "hailuo"),
        arrayOf("inflection", "inflection"), arrayOf("jina", "jina"), arrayOf("exaone", "lg"),
        arrayOf("llava", "llava"), arrayOf("menlo", "menlo"), arrayOf("modelscope", "modelscope"),
        arrayOf("nebius", "nebius"), arrayOf("rwkv", "rwkv"), arrayOf("siliconflow", "siliconcloud"),
        arrayOf("siliconcloud", "siliconcloud"), arrayOf("skywork", "skywork"), arrayOf("stable-diffusion", "stability"),
        arrayOf("stability", "stability"), arrayOf("volcengine", "volcengine"), arrayOf("voyage", "voyage"),
        arrayOf("workersai", "workersai"), arrayOf("cloudflare", "workersai"), arrayOf("yandex", "yandex"),
        arrayOf("zeroone", "zeroone"), arrayOf("antgroup", "antgroup"), arrayOf("ant-group", "antgroup"),
        arrayOf("flux", "bfl"), arrayOf("bfl", "bfl"), arrayOf("kling", "kling"),
        arrayOf("luma", "luma"), arrayOf("midjourney", "midjourney"), arrayOf("pika", "pika"),
        arrayOf("runway", "runway"), arrayOf("vidu", "vidu"), arrayOf("dall-e", "openai"),
        arrayOf("dalle", "openai"), arrayOf("sora", "sora"), arrayOf("kiro", "kiro"),
        arrayOf("antigravity", "antigravity"), arrayOf("big-pickle", "opencode"), arrayOf("big pickle", "opencode"),
        arrayOf("openrouter", "openrouter"), arrayOf("opencode", "opencode"), arrayOf("groq", "groq"),
        arrayOf("together", "together"), arrayOf("fireworks", "fireworks"), arrayOf("cerebras", "cerebras"),
        arrayOf("deepinfra", "deepinfra"), arrayOf("sambanova", "sambanova"), arrayOf("novita", "novita"),
        arrayOf("chutes", "chutes"), arrayOf("hyperbolic", "hyperbolic"), arrayOf("kluster", "kluster"),
        arrayOf("featherless", "featherless"), arrayOf("replicate", "replicate"), arrayOf("fal=", "fal"),
        arrayOf("fal-", "fal"), arrayOf("huggingface", "huggingface"), arrayOf("hugging-face", "huggingface"),
        arrayOf("venice", "venice"), arrayOf("bedrock", "bedrock"), arrayOf("amazon", "bedrock"),
        arrayOf("nova", "nova")
    )

internal fun matchModelKeywordCandidates(t: String): List<String> {
    val out = ArrayList<String>()
    for (pair in MODEL_KEYWORDS) {
        val hit = when {
            pair[0].endsWith("=") ->
                t == pair[0].substring(0, pair[0].length - 1)
            pair[0].startsWith("^") -> t.startsWith(pair[0].substring(1))
            else -> t.contains(pair[0])
        }
        if (hit && pair[1] !in out) out.add(pair[1])
    }
    return out
}

/**
 * Avatar huruf untuk model/provider yang icon aslinya tidak dikenal:
 * rounded tile berisi huruf pertama (iceman -> I), warna latar
 * konsisten dari hash nama, teks putih.
 */
internal fun AgentsController.letterAvatarDrawable(
    text: String?, sizeDp: Int
): Drawable {
    var base = text?.trim() ?: ""
    val space = base.indexOf(' ')
    if (space > 0) base = base.substring(0, space)
    val segments = base.split("/")
    if (segments.size >= 3) {
        // "openrouter/particle-ai/particle-1" -> P dari provider
        // aslinya, bukan gateway-nya.
        base = segments[segments.size - 2]
    } else if (segments.size == 2) {
        base = segments[1]
    }
    var start = 0
    while (start < base.length && !Character.isLetterOrDigit(base[start])) {
        start++
    }
    val letter = if (start < base.length) {
        base.substring(start, start + 1).uppercase(Locale.ROOT)
    } else {
        "?"
    }
    val palette = intArrayOf(
        0xFF6C5CE7.toInt(), 0xFF0F766E.toInt(), 0xFFB45309.toInt(),
        0xFFBE185D.toInt(), 0xFF1D4ED8.toInt(), 0xFF15803D.toInt(),
        0xFF9333EA.toInt(), 0xFFC2410C.toInt(), 0xFF0369A1.toInt(),
        0xFFA21CAF.toInt(), 0xFF4D7C0F.toInt(), 0xFF9F1239.toInt()
    )
    val bg = palette[Math.abs(base.lowercase(Locale.ROOT).hashCode()) %
        palette.size]
    val px = maxOf(dp(sizeDp.toFloat()), 24)
    val bitmap = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = bg
    val radius = px * 0.28f
    canvas.drawRoundRect(RectF(0f, 0f, px.toFloat(), px.toFloat()),
        radius, radius, paint)
    paint.color = 0xFFFFFFFF.toInt()
    paint.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    paint.textSize = px * 0.52f
    paint.textAlign = Paint.Align.CENTER
    val metrics = paint.fontMetrics
    canvas.drawText(letter, px / 2f,
        px / 2f - (metrics.ascent + metrics.descent) / 2f, paint)
    return BitmapDrawable(activity.resources, bitmap)
}

/**
 * Icon model ukuran sizeDp: logo asli bila dikenal, avatar huruf
 * bila tidak.
 */
internal fun AgentsController.modelIconView(
    text: String?, sizeDp: Int
): ImageView {
    val icon = ImageView(activity)
    val res = modelIconRes(text)
    if (res != 0) {
        icon.setImageResource(res)
    } else {
        icon.setImageDrawable(letterAvatarDrawable(text, sizeDp))
    }
    icon.scaleType = ImageView.ScaleType.FIT_CENTER
    icon.layoutParams = LinearLayout.LayoutParams(
        dp(sizeDp.toFloat()), dp(sizeDp.toFloat()))
    return icon
}

internal fun AgentsController.renderAgentList() {
    val list = agentList ?: return
    list.removeAllViews()
    val ubuntuInstalled = RootfsInstaller.isInstalled(activity)
    val ubuntuBusy = RootfsInstaller.isBusy()
    agentListNote?.text = when {
        ubuntuBusy -> "Ubuntu is busy installing or changing. " +
            "Agents will be checked when it is ready."
        ubuntuInstalled -> "Agents are installed inside your Ubuntu, " +
            "not bundled in the APK. Sign in with each agent's own account."
        else -> "Install Ubuntu first from the Terminal tab, " +
            "then agents can be installed inside it."
    }
    val agents = AgentCatalog.all(activity)
    for (agent in agents) {
        list.addView(agentRow(agent, ubuntuInstalled, ubuntuBusy))
    }
    val addRow = LinearLayout(activity)
    addRow.orientation = LinearLayout.HORIZONTAL
    addRow.gravity = Gravity.CENTER_VERTICAL
    addRow.setPadding(dp(12), dp(10), dp(12), dp(10))
    addRow.background = glassRipple(false)
    val plus = text("+", 20, color(R.color.accent_2), "sans")
    plus.gravity = Gravity.CENTER
    plus.setBackgroundResource(R.drawable.bg_icon_circle)
    addRow.addView(plus, LinearLayout.LayoutParams(dp(44), dp(44)))
    val addTexts = LinearLayout(activity)
    addTexts.orientation = LinearLayout.VERTICAL
    val addParams = LinearLayout.LayoutParams(
        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    addParams.leftMargin = dp(10)
    addTexts.addView(text("Add a custom agent", 15,
        color(R.color.text_primary), "sansm"))
    addTexts.addView(text("Any ACP agent over stdio", 12.5f,
        color(R.color.text_faint), "sans"))
    addRow.addView(addTexts, addParams)
    addRow.addView(text("›", 18, color(R.color.text_faint), "sans"))
    addRow.setOnClickListener { showCustomAgentDialog() }
    val rowParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT)
    rowParams.bottomMargin = dp(8)
    addRow.layoutParams = rowParams
    list.addView(addRow)
}

internal fun AgentsController.agentRow(
    agent: AgentCatalog.Agent,
    ubuntuInstalled: Boolean = RootfsInstaller.isInstalled(activity),
    ubuntuBusy: Boolean = RootfsInstaller.isBusy()
): View {
    val known = knownAgentIds.contains(agent.id)
    val installed = ubuntuInstalled && known &&
        installedPaths.containsKey(agent.id)
    val row = LinearLayout(activity)
    row.orientation = LinearLayout.HORIZONTAL
    row.gravity = Gravity.CENTER_VERTICAL
    row.setPadding(dp(12), dp(10), dp(10), dp(10))
    row.background = glassRipple(installed)
    row.addView(agentIconView(agent, 44))

    val texts = LinearLayout(activity)
    texts.orientation = LinearLayout.VERTICAL
    val textsParams = LinearLayout.LayoutParams(
        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    textsParams.leftMargin = dp(11)
    textsParams.rightMargin = dp(10)
    val name = text(agent.name, 16, color(R.color.text_primary), "sansm")
    name.maxLines = 1
    name.ellipsize = TextUtils.TruncateAt.END
    texts.addView(name)
    val active = AgentsController.activeAgent
    val currentClient = AgentsController.client
    val running = active != null && active.id == agent.id &&
        currentClient != null && !currentClient.isClosed()
    val sub = text(
        if (running) "Running · " + AgentsController.cwd
        else agent.subtitle,
        12.5f, color(R.color.text_faint), "sans")
    sub.maxLines = 1
    sub.ellipsize = TextUtils.TruncateAt.END
    texts.addView(sub)
    row.addView(texts, textsParams)

    val pill = text(
        when {
            ubuntuBusy -> "Ubuntu busy"
            !ubuntuInstalled -> "Install Ubuntu first"
            installed -> "● Installed"
            !known && detectionFailed -> "Check failed"
            !known -> "Checking…"
            else -> "Not installed"
        },
        12, if (installed && !ubuntuBusy) color(R.color.accent)
        else color(R.color.text_muted),
        "sansm")
    pill.background = glassPill(installed && !ubuntuBusy)
    pill.setPadding(dp(9), dp(4), dp(9), dp(4))
    pill.maxLines = 1
    row.addView(pill)
    val chevron = text("›", 18, color(R.color.text_faint), "sans")
    val chevronParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT)
    chevronParams.leftMargin = dp(8)
    row.addView(chevron, chevronParams)

    row.setOnClickListener { onAgentTap(agent) }
    if (agent.custom) {
        row.setOnLongClickListener {
            showConfirm("Delete custom agent?",
                agent.name + " will be removed from the list.") {
                AgentCatalog.removeCustom(activity, agent.id)
                knownAgentIds.remove(agent.id)
                installedPaths.remove(agent.id)
                AgentsController.installedVersions.remove(agent.id)
                AgentsController.latestVersions.remove(agent.id)
                renderAgentList()
            }
            true
        }
    }
    val params = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT)
    params.bottomMargin = dp(8)
    row.layoutParams = params
    return row
}

internal fun AgentsController.agentPrefs(): SharedPreferences {
    return activity.getSharedPreferences("agents", 0)
}

internal fun AgentsController.saveLastSession() {
    val active = AgentsController.activeAgent
    val currentSessionId = AgentsController.sessionId
    if (AgentsController.emptyNewSession || active == null ||
        currentSessionId.isNullOrEmpty()) return
    agentPrefs().edit()
        .putString("lastSessionId:" + active.id, currentSessionId)
        .putString("lastSessionCwd:" + active.id, AgentsController.cwd)
        .putString("lastSessionTitle:" + active.id,
            AgentsController.sessionTitle ?: "")
        .putLong("lastSessionAt:" + active.id,
            System.currentTimeMillis())
        .apply()
}

internal fun AgentsController.clearStoredSession(agentId: String) {
    agentPrefs().edit()
        .remove("lastSessionId:" + agentId)
        .remove("lastSessionCwd:" + agentId)
        .remove("lastSessionTitle:" + agentId)
        .remove("lastSessionAt:" + agentId)
        .apply()
}

internal fun AgentsController.onAgentTap(agent: AgentCatalog.Agent) {
    if (RootfsInstaller.isBusy()) {
        // Switch/delete/install rootfs jalan: jangan deteksi,
        // jangan start agent, apa pun status installed-nya.
        renderAgentList()
        activity.showSnackbar("Ubuntu is busy installing or " +
            "changing — wait until it finishes.")
        return
    }
    if (!RootfsInstaller.isInstalled(activity)) {
        // Langsung ke Terminal: di sana picker versi Ubuntu
        // muncul (atau snackbar busy bila rootfs sedang berubah).
        activity.openTerminal()
        return
    }
    if (!knownAgentIds.contains(agent.id)) {
        showDetectionSheet(agent, true)
        refreshDetection()
        return
    }
    if (installedPaths.containsKey(agent.id)) {
        val active = AgentsController.activeAgent
        val currentClient = AgentsController.client
        val inMemory = active != null && active.id == agent.id && chatVisible ||
            active != null && active.id == agent.id &&
            currentClient != null && !currentClient.isClosed() &&
            AgentsController.sessionId != null
        val storedId = agentPrefs().getString(
            "lastSessionId:" + agent.id, "")
        if (inMemory) {
            openChat(agent, 0)
        } else if (storedId.isNullOrEmpty()) {
            openChat(agent, 3)
        } else {
            showSessionChoice(agent)
        }
    } else {
        showAgentDetail(agent)
    }
}

internal fun AgentsController.showSessionChoice(agent: AgentCatalog.Agent) {
    val storedId = agentPrefs().getString(
        "lastSessionId:" + agent.id, "")
    val storedTitle = agentPrefs().getString(
        "lastSessionTitle:" + agent.id, "")
    val storedCwd = agentPrefs().getString(
        "lastSessionCwd:" + agent.id, "/root")
    val storedAt = agentPrefs().getLong(
        "lastSessionAt:" + agent.id, 0)
    val sheet = BottomSheet(activity, 0.6f)
    val box = sheet.scrollContent(16)
    val head = LinearLayout(activity)
    head.orientation = LinearLayout.HORIZONTAL
    head.gravity = Gravity.CENTER_VERTICAL
    val iconRes = agentIconRes(agent)
    if (iconRes != 0) {
        val icon = ImageView(activity)
        icon.setImageResource(iconRes)
        icon.scaleType = ImageView.ScaleType.FIT_CENTER
        head.addView(icon, LinearLayout.LayoutParams(dp(40), dp(40)))
    }
    val titles = LinearLayout(activity)
    titles.orientation = LinearLayout.VERTICAL
    titles.setPadding(dp(10), 0, 0, 0)
    titles.addView(text(agent.name, 18,
        color(R.color.text_primary), "sansm"))
    titles.addView(text("How do you want to continue?", 13,
        color(R.color.text_muted), "sans"))
    head.addView(titles)
    box.addView(head)
    if (!storedId.isNullOrEmpty()) {
        val label = if (storedTitle.isNullOrEmpty()) "Last session"
            else storedTitle
        val meta = storedCwd +
            if (storedAt > 0) "  ·  " +
                relativeTime(storedAt.toString()) else ""
        addChoiceRow(box, "▶", "Continue last session",
            label + "\n" + meta, true) {
            sheet.dismiss()
            openChat(agent, 1)
        }
    }
    addChoiceRow(box, "☰", "Browse sessions",
        "View and continue another session", false) {
        sheet.dismiss()
        openChat(agent, 2)
    }
    addChoiceRow(box, "＋", "New session",
        "Start fresh; the agent starts right away",
        false) {
        sheet.dismiss()
        openChat(agent, 3)
    }
    sheet.show()
}

internal fun AgentsController.addChoiceRow(
    box: LinearLayout, glyph: String, title: String,
    subtitle: String, primary: Boolean, action: Runnable
) {
    val row = LinearLayout(activity)
    row.orientation = LinearLayout.HORIZONTAL
    row.gravity = Gravity.CENTER_VERTICAL
    row.setPadding(dp(12), dp(10), dp(12), dp(10))
    row.background = glassRipple(primary)
    val icon = text(glyph, 17, color(R.color.accent), "sansm")
    icon.gravity = Gravity.CENTER
    row.addView(icon, LinearLayout.LayoutParams(dp(34),
        ViewGroup.LayoutParams.WRAP_CONTENT))
    val texts = LinearLayout(activity)
    texts.orientation = LinearLayout.VERTICAL
    texts.setPadding(dp(8), 0, 0, 0)
    texts.addView(text(title, 15, color(R.color.text_primary),
        "sansm"))
    val sub = text(subtitle, 12.5f,
        color(R.color.text_muted), "sans")
    sub.setPadding(0, dp(3), 0, 0)
    sub.maxLines = 2
    sub.ellipsize = TextUtils.TruncateAt.END
    texts.addView(sub)
    row.addView(texts, LinearLayout.LayoutParams(0,
        ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    val chevron = text("›", 18, color(R.color.text_faint), "sans")
    row.addView(chevron)
    val params = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT)
    params.topMargin = dp(8)
    row.layoutParams = params
    row.setOnClickListener { action.run() }
    box.addView(row)
}

internal fun AgentsController.refreshDetection() {
    lastDetectionBusy = RootfsInstaller.isBusy()
    lastDetectionInstalled = RootfsInstaller.isInstalled(activity)
    renderAgentList()
    if (RootfsInstaller.isBusy()) {
        // Jangan spawn proot di tengah switch/delete/install;
        // hasil deteksi lama dipertahankan di balik pill busy,
        // transisi busy selesai memicu deteksi ulang.
        return
    }
    if (!RootfsInstaller.isInstalled(activity)) {
        // Tanpa Ubuntu tidak ada yang bisa dideteksi: jangan
        // biarkan pill "Checking…" berputar selamanya.
        knownAgentIds.clear()
        installedPaths.clear()
        detectionFailed = false
        renderAgentList()
        resolveDetectionWaiters()
        return
    }
    if (detecting) return
    detecting = true
    val agents = AgentCatalog.all(activity)
    val snapshotIds = agents.map { it.id }.toSet()
    Thread({
        val found = HashMap<String, String>()
        var success = false
        try {
            val process = ProotLauncher.startProcess(activity, "/root",
                listOf("/bin/bash", "-lc",
                    AgentCatalog.detectScript(agents)))
            BufferedReader(
                InputStreamReader(process.inputStream,
                    StandardCharsets.UTF_8)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    val parts = line.split("\t", limit = 2)
                    if (parts.size == 2) found[parts[0]] = parts[1]
                }
            }
            success = if (process.waitFor(20, TimeUnit.SECONDS)) {
                process.exitValue() == 0
            } else {
                process.destroyForcibly()
                false
            }
        } catch (e: Exception) {
            Log.w(AgentsController.TAG, "Agent detection failed", e)
        }
        ui.post {
            detecting = false
            if (RootfsInstaller.isBusy()) {
                renderAgentList()
                return@post
            }
            if (!RootfsInstaller.isInstalled(activity)) {
                knownAgentIds.clear()
                installedPaths.clear()
                detectionFailed = false
                renderAgentList()
                resolveDetectionWaiters()
                return@post
            }
            if (success) {
                detectionFailed = false
                installedPaths.clear()
                installedPaths.putAll(found)
                knownAgentIds.clear()
                knownAgentIds.addAll(snapshotIds)
            } else {
                /* Deteksi gagal bukan bukti "not installed":
                   pertahankan hasil lama, yang belum diketahui
                   tetap checking/check-failed. */
                detectionFailed = true
            }
            renderAgentList()
            resolveDetectionWaiters()
            /* Katalog berubah saat deteksi jalan (custom agent
               ditambah/dihapus): snapshot tadi tidak mencakup
               agent baru, deteksi ulang supaya tidak nyangkut
               di "Checking…" selamanya. */
            if (success && RootfsInstaller.isInstalled(activity) &&
                AgentCatalog.all(activity).any {
                    !knownAgentIds.contains(it.id)
                }) {
                refreshDetection()
            }
        }
    }, "agent-detect").start()
}

/** Selesaikan tap/detail yang menunggu deteksi, dan segarkan
 *  sheet detail terbuka bila statusnya berubah. */
internal fun AgentsController.resolveDetectionWaiters() {
    if (!RootfsInstaller.isInstalled(activity)) {
        pendingDetectionSheet?.dismiss()
        pendingDetectionAgent = null
        pendingDetectionSheet = null
        detailSheet?.dismiss()
        detailAgent = null
        detailSheet = null
        return
    }
    val pending = pendingDetectionAgent
    if (pending != null) {
        if (knownAgentIds.contains(pending.id)) {
            val asTap = pendingDetectionAsTap
            val sheet = pendingDetectionSheet
            pendingDetectionAgent = null
            pendingDetectionSheet = null
            sheet?.dismiss()
            if (asTap) onAgentTap(pending) else showAgentDetail(pending)
        } else if (detectionFailed && !detecting) {
            val asTap = pendingDetectionAsTap
            val sheet = pendingDetectionSheet
            pendingDetectionAgent = null
            pendingDetectionSheet = null
            sheet?.dismiss()
            showDetectionSheet(pending, asTap)
        }
        return
    }
    val openAgent = detailAgent
    val openSheet = detailSheet
    if (openAgent != null && openSheet != null &&
        knownAgentIds.contains(openAgent.id) &&
        installedPaths.containsKey(openAgent.id) != detailInstalled) {
        detailAgent = null
        detailSheet = null
        openSheet.dismiss()
        showAgentDetail(openAgent)
    }
}
