package lauz.dev.ui.agents

import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import lauz.dev.R
import lauz.dev.core.json.Json
import lauz.dev.data.acp.*
import lauz.dev.data.rootfs.RootfsInstaller
import lauz.dev.ui.MainActivity
import lauz.dev.ui.common.BottomSheet
import lauz.dev.ui.font
import lauz.dev.ui.showSnackbar

// ---------- custom provider OpenCode ----------

internal fun AgentsController.opencodeConfigFile(): File =
    File(RootfsInstaller.rootfsDir(activity),
        "root/.config/opencode/opencode.json")

/** Baca opencode.json; null bila file belum ada. Lempar bila rusak. */
@Suppress("UNCHECKED_CAST")
internal fun AgentsController.readOpencodeConfig():
        MutableMap<String, Any?>? {
    val file = opencodeConfigFile()
    if (!file.isFile) return null
    val text = String(Files.readAllBytes(file.toPath()),
        StandardCharsets.UTF_8)
    if (text.trim().isEmpty()) return LinkedHashMap()
    return Json.parseObject(text) as MutableMap<String, Any?>
}

internal fun AgentsController.writeOpencodeConfig(
    config: Map<String, Any?>
) {
    val file = opencodeConfigFile()
    val parent = file.parentFile
    if (parent != null && !parent.isDirectory) parent.mkdirs()
    if (file.isFile) {
        val backup = File(parent, "opencode.json.bak")
        if (!backup.exists()) {
            Files.copy(file.toPath(), backup.toPath())
        }
    }
    val tmp = File(parent, "opencode.json.tmp")
    Files.write(tmp.toPath(),
        (Json.stringify(config) + "\n").toByteArray(StandardCharsets.UTF_8))
    if (!tmp.renameTo(file)) {
        Files.move(tmp.toPath(), file.toPath(),
            StandardCopyOption.REPLACE_EXISTING)
    }
}

/** Provider custom dari format v2 "providers" + v1 "provider". */
@Suppress("UNCHECKED_CAST")
internal fun customProviders(
    config: Map<String, Any?>?
): Map<String, MutableMap<String, Any?>> {
    val out = LinkedHashMap<String, MutableMap<String, Any?>>()
    if (config == null) return out
    for (key in arrayOf("provider", "providers")) {
        val all = Json.obj(config, key) ?: continue
        for ((id, value) in all) {
            val provider = Json.obj(value)
            if (provider != null) {
                out[id] = provider as MutableMap<String, Any?>
            }
        }
    }
    return out
}

internal fun providerBaseUrl(
    provider: Map<String, Any?>
): String {
    val settings = Json.obj(provider, "settings")
        ?: Json.obj(provider, "options")
    return if (settings == null) ""
        else Json.str(settings, "baseURL", "") ?: ""
}

/** Salin dalam Map/List hasil parse JSON. */
internal fun deepCopyJson(value: Any?): Any? {
    if (value is Map<*, *>) {
        val copy = LinkedHashMap<String, Any?>()
        for ((key, entryValue) in value) {
            copy[key.toString()] = deepCopyJson(entryValue)
        }
        return copy
    }
    if (value is List<*>) {
        val copy = ArrayList<Any?>()
        for (item in value) copy.add(deepCopyJson(item))
        return copy
    }
    return value
}

/** Map JSON bersarang sebagai MutableMap (hasil parse/deep-copy). */
@Suppress("UNCHECKED_CAST")
internal fun mutableJsonObj(
    map: Map<String, Any?>?, key: String
): MutableMap<String, Any?>? =
    Json.obj(map, key) as MutableMap<String, Any?>?

internal fun AgentsController.showCustomProviders() {
    val config: MutableMap<String, Any?>?
    try {
        config = readOpencodeConfig()
    } catch (e: Exception) {
        showBrokenConfigSheet()
        return
    }
    val providers = customProviders(config)
    val sheet = BottomSheet(activity, 0.72f)
    val box = sheet.scrollContent(16)
    box.addView(text("Custom provider", 18,
        color(R.color.text_primary), "sansm"))
    val hint = text("Your own OpenAI-compatible provider for " +
        "OpenCode. Saved to ~/.config/opencode/opencode.json " +
        "in your Ubuntu; the API key lives only in that file.",
        13, color(R.color.text_muted), "sans")
    hint.setPadding(0, dp(4), 0, dp(8))
    box.addView(hint)
    if (providers.isEmpty()) {
        val empty = text("No custom providers yet.",
            14, color(R.color.text_faint), "sans")
        empty.setPadding(0, dp(10), 0, dp(4))
        box.addView(empty)
    }
    for ((id, provider) in providers) {
        val models = Json.obj(provider, "models")
        val modelCount = models?.size ?: 0
        val row = LinearLayout(activity)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(12), dp(8), dp(12), dp(8))
        row.minimumHeight = dp(48)
        row.setBackgroundResource(R.drawable.bg_row_ripple)
        row.addView(modelIconView(id + " " +
            (Json.str(provider, "name", "") ?: "") +
            " " + providerBaseUrl(provider), 28))
        val rowTexts = LinearLayout(activity)
        rowTexts.orientation = LinearLayout.VERTICAL
        val rowTextsParams = LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        rowTextsParams.leftMargin = dp(11)
        rowTexts.addView(text(Json.str(provider, "name", id) ?: id, 15,
            color(R.color.text_primary), "sansm"))
        rowTexts.addView(text(id + " · " + providerBaseUrl(provider) +
            " · " + modelCount + " model", 12.5f,
            color(R.color.text_faint), "sans"))
        row.addView(rowTexts, rowTextsParams)
        row.setOnClickListener {
            sheet.dismiss()
            showProviderForm(id, provider)
        }
        row.setOnLongClickListener {
            showConfirm("Delete provider " + id + "?",
                "This provider will be removed from opencode.json. " +
                    "Its models will no longer appear in the picker.",
                Runnable { deleteProvider(id) })
            true
        }
        box.addView(row)
        box.addView(listDivider())
    }
    val add: Button = primaryButton("＋ Add provider")
    add.setOnClickListener {
        sheet.dismiss()
        showProviderForm(null, null)
    }
    box.addView(add, buttonParams(dp(16)))
    sheet.show()
}

internal fun AgentsController.showBrokenConfigSheet() {
    val sheet = BottomSheet(activity, 0.5f)
    val box = sheet.scrollContent(16)
    box.addView(text("opencode.json is corrupted", 17,
        color(R.color.text_primary), "sansm"))
    val body = text("The file ~/.config/opencode/opencode.json " +
        "can't be read as JSON. You can back up the old file and " +
        "create a fresh one, or fix it manually " +
        "in the terminal.", 14, color(R.color.text_muted), "sans")
    body.setPadding(0, dp(8), 0, 0)
    box.addView(body)
    val fresh = primaryButton("Back up & start fresh")
    fresh.setOnClickListener {
        try {
            val file = opencodeConfigFile()
            val backup = File(file.parentFile,
                "opencode.json.broken-" + System.currentTimeMillis())
            Files.move(file.toPath(), backup.toPath())
            sheet.dismiss()
            showCustomProviders()
        } catch (e: Exception) {
            activity.showSnackbar("Backup failed: " + e.message)
        }
    }
    box.addView(fresh, buttonParams(dp(18)))
    val cancel = secondaryButton("Cancel")
    cancel.setOnClickListener { sheet.dismiss() }
    box.addView(cancel, buttonParams(dp(10)))
    sheet.show()
}

internal fun AgentsController.deleteProvider(id: String) {
    try {
        val config = readOpencodeConfig() ?: return
        for (key in arrayOf("providers", "provider")) {
            mutableJsonObj(config, key)?.remove(id)
        }
        writeOpencodeConfig(config)
        activity.showSnackbar("Provider " + id + " deleted")
        restartOpencodeIfRunning()
    } catch (e: Exception) {
        activity.showSnackbar("Delete failed: " + e.message)
    }
}

internal fun AgentsController.restartOpencodeIfRunning() {
    val activeAgent = AgentsController.activeAgent
    val client = AgentsController.client
    if (activeAgent != null && activeAgent.id == "opencode"
        && client != null && !client.isClosed()) {
        val sessionId = AgentsController.sessionId
        if (!sessionId.isNullOrEmpty()) {
            AgentsController.lastSessionId = sessionId
            AgentsController.lastSessionCwd = AgentsController.cwd
        }
        stopAgentProcess()
        AgentsController.sessionId = null
        setStatus("OpenCode restarted; send a chat to continue")
        updateSendButton()
        activity.showSnackbar(
            "OpenCode restarted so the new models appear")
    }
}

internal fun AgentsController.labeledInput(
    box: LinearLayout, label: String, hint: String, value: String?
): EditText {
    val title = text(label, 13, color(R.color.text_muted), "sansm")
    title.setPadding(0, dp(14), 0, dp(6))
    box.addView(title)
    val edit = input(hint)
    if (value != null) edit.setText(value)
    box.addView(edit)
    return edit
}

internal fun AgentsController.showProviderForm(
    existingId: String?, existing: MutableMap<String, Any?>?
) {
    val sheet = BottomSheet(activity, 0.92f)
    val box = sheet.scrollContent(16)
    box.addView(text(if (existingId == null)
        "Add custom provider" else "Edit provider", 18,
        color(R.color.text_primary), "sansm"))
    var settings: Map<String, Any?>? = if (existing == null) null
        else Json.obj(existing, "settings")
    if (settings == null && existing != null) {
        settings = Json.obj(existing, "options")
    }
    val name = labeledInput(box, "Provider name",
        "My Provider", if (existing == null) ""
            else Json.str(existing, "name", "") ?: "")
    val idInput = labeledInput(box, "Provider ID",
        "my-provider", existingId ?: "")
    val baseUrl = labeledInput(box, "Base URL",
        "https://api.example.com/v1",
        if (settings == null) ""
            else Json.str(settings, "baseURL", "") ?: "")

    // API key: satu box, icon mata DI DALAM box sebelah kanan.
    val keyTitle: TextView = text("API key", 13,
        color(R.color.text_muted), "sansm")
    keyTitle.setPadding(0, dp(10), 0, dp(4))
    box.addView(keyTitle)
    val keyBox = FrameLayout(activity)
    keyBox.background = glass(AgentsController.GLASS_DEEP,
        AgentsController.GLASS_BORDER, 14)
    val apiKey = input("Leave empty if using auth login")
    apiKey.background = null
    apiKey.setPadding(dp(12), dp(10), dp(52), dp(10))
    apiKey.inputType = InputType.TYPE_CLASS_TEXT or
        InputType.TYPE_TEXT_VARIATION_PASSWORD
    if (settings != null) {
        val saved = Json.str(settings, "apiKey", "") ?: ""
        if (saved.startsWith("{env:")) {
            apiKey.hint = "Saved " + saved + " — leave empty to keep it"
        } else {
            apiKey.setText(saved)
        }
    }
    keyBox.addView(apiKey, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT))
    val eye: ImageView = iconView(R.drawable.ic_eye,
        color(R.color.text_muted), 22)
    eye.setPadding(dp(13), dp(13), dp(13), dp(13))
    val eyeParams = FrameLayout.LayoutParams(dp(48), dp(48))
    eyeParams.gravity = Gravity.END or Gravity.CENTER_VERTICAL
    eye.layoutParams = eyeParams
    var keyVisible = false
    eye.contentDescription = "Show API key"
    eye.setOnClickListener {
        keyVisible = !keyVisible
        val cursor = apiKey.selectionStart
        apiKey.inputType = InputType.TYPE_CLASS_TEXT or
            (if (keyVisible)
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            else InputType.TYPE_TEXT_VARIATION_PASSWORD)
        apiKey.typeface = activity.font("sans")
        apiKey.requestFocus()
        apiKey.setSelection(maxOf(0, minOf(cursor, apiKey.text.length)))
        eye.setImageResource(if (keyVisible)
            R.drawable.ic_eye_off else R.drawable.ic_eye)
        eye.contentDescription = if (keyVisible)
            "Hide API key" else "Show API key"
    }
    keyBox.addView(eye)
    box.addView(keyBox)

    // Pilihan model + catatan + tombol Save: ProviderModelPicker.kt
    buildProviderModelPicker(sheet, box, existingId, existing,
        name, idInput, baseUrl, apiKey)
    sheet.show()
}
