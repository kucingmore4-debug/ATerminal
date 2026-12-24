package lauz.dev.ui.agents

import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import lauz.dev.R
import lauz.dev.core.json.Json
import lauz.dev.ui.MainActivity
import lauz.dev.ui.common.BottomSheet
import lauz.dev.ui.showSnackbar

// ---------- pilihan model ----------

/**
 * Bagian model dari form provider: box ID manual, dropdown
 * multi-select yang scroll di dalam, box context, daftar
 * terpilih, lalu catatan + tombol Save provider.
 */
@Suppress("UNCHECKED_CAST")
internal fun AgentsController.buildProviderModelPicker(
    sheet: BottomSheet, box: LinearLayout,
    existingId: String?, existing: MutableMap<String, Any?>?,
    name: EditText, idInput: EditText,
    baseUrl: EditText, apiKey: EditText
) {
    val modelsTitle = text("Model", 15,
        color(R.color.text_primary), "sansm")
    modelsTitle.setPadding(0, dp(12), 0, dp(4))
    box.addView(modelsTitle)
    // Model terpilih: [id, nama tampil, context]
    val selected = ArrayList<Array<String>>()
    if (existing != null) {
        val models = Json.obj(existing, "models")
        if (models != null) {
            for ((modelId, value) in models) {
                val model = Json.obj(value)
                var ctx = ""
                if (model != null) {
                    val limit = Json.obj(model, "limit")
                    val context = limit?.get("context")
                    if (context is Number) {
                        ctx = context.toLong().toString()
                    }
                }
                selected.add(arrayOf(modelId,
                    if (model == null) modelId
                    else Json.str(model, "name", modelId) ?: modelId,
                    ctx))
            }
        }
    }
    var focused = if (selected.isEmpty()) -1 else 0
    var fetchedCache: List<Array<String>>? = null
    var fetching = false
    var dropdownOpen = false
    var dropdownShown = 60
    var syncing = false

    // Box ID model: ketik manual, kanan ada teks hitungan model.
    val modelBox = FrameLayout(activity)
    modelBox.background = glass(AgentsController.GLASS_DEEP,
        AgentsController.GLASS_BORDER, 14)
    val modelInput = input("Type a model ID, e.g. gpt-5")
    modelInput.background = null
    modelInput.setPadding(dp(12), dp(10), dp(108), dp(10))
    modelBox.addView(modelInput, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT))
    val countView = text("0 model  ⌄", 13,
        color(R.color.accent), "sansm")
    countView.gravity = Gravity.CENTER
    countView.background = glassPill(true)
    countView.setPadding(dp(10), dp(6), dp(10), dp(6))
    val countParams = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, dp(34))
    countParams.gravity = Gravity.END or Gravity.CENTER_VERTICAL
    countParams.rightMargin = dp(7)
    countView.layoutParams = countParams
    modelBox.addView(countView)
    box.addView(modelBox)

    // Dropdown list model di bawah box.
    val dropdown = LinearLayout(activity)
    dropdown.orientation = LinearLayout.VERTICAL
    dropdown.background = glass(AgentsController.GLASS,
        AgentsController.GLASS_BORDER_BRIGHT, 16)
    dropdown.setPadding(dp(8), dp(8), dp(8), dp(4))
    dropdown.visibility = View.GONE
    val modelSearch = input("Search models…")
    setSearchIcon(modelSearch)
    dropdown.addView(modelSearch)
    // List dibatasi ±10 baris; sisanya scroll di dalam list ini
    // sendiri, bukan seluruh sheet/form yang ikut bergerak.
    val dropdownScroll = ScrollView(activity)
    dropdownScroll.isNestedScrollingEnabled = true
    dropdownScroll.isVerticalScrollBarEnabled = true
    dropdownScroll.isScrollbarFadingEnabled = false
    dropdownScroll.setOnTouchListener { v, _ ->
        // Sentuhan di dalam list milik list: form/sheet di luar
        // tidak boleh mencuri gerakan scroll-nya.
        v.parent?.requestDisallowInterceptTouchEvent(true)
        false
    }
    val dropdownList = LinearLayout(activity)
    dropdownList.orientation = LinearLayout.VERTICAL
    dropdownScroll.addView(dropdownList, ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT))
    val dropdownScrollParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(380))
    dropdownScrollParams.topMargin = dp(6)
    dropdown.addView(dropdownScroll, dropdownScrollParams)
    sheet.registerScrollable(dropdownScroll)
    val dropdownDone = text("Done", 14,
        color(R.color.accent), "sansm")
    dropdownDone.gravity = Gravity.CENTER
    dropdownDone.setPadding(0, dp(10), 0, dp(8))
    dropdownDone.setBackgroundResource(R.drawable.bg_row_ripple)
    dropdown.addView(dropdownDone)
    val dropdownParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT)
    dropdownParams.topMargin = dp(8)
    box.addView(dropdown, dropdownParams)

    // Box context di bawah box model.
    val contextTitle = text("Context", 13,
        color(R.color.text_muted), "sansm")
    contextTitle.setPadding(0, dp(10), 0, dp(4))
    box.addView(contextTitle)
    val contextInput = input("e.g. 200000")
    contextInput.inputType = InputType.TYPE_CLASS_NUMBER
    box.addView(contextInput)
    val addManual = text("＋ Add model manually", 14,
        color(R.color.accent), "sansm")
    addManual.setPadding(0, dp(10), 0, dp(2))
    box.addView(addManual)

    // Model terpilih: baris ringkas icon | id ... context | hapus.
    val chipsBox = LinearLayout(activity)
    chipsBox.orientation = LinearLayout.VERTICAL
    val chipsParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT)
    chipsParams.topMargin = dp(8)
    box.addView(chipsBox, chipsParams)

    // Scroll form luar, untuk menjaga posisi saat memilih model:
    // daftar terpilih di bawah bertambah tinggi, form tidak
    // boleh melompat balik.
    val formScroll = box.parent as? ScrollView
    var renderChips: () -> Unit = {}
    var renderDropdown: () -> Unit = {}
    val syncBoxes: () -> Unit = {
        syncing = true
        if (focused >= 0 && focused < selected.size) {
            // Hanya tulis bila berubah: setText yang tidak perlu
            // bisa membuat form melompat ke field yang fokus
            // saat user sedang memilih di list.
            if (modelInput.text.toString() != selected[focused][0]) {
                modelInput.setText(selected[focused][0])
            }
            if (contextInput.text.toString() != selected[focused][2]) {
                contextInput.setText(selected[focused][2])
            }
        }
        countView.text = selected.size.toString() + " model  " +
            (if (dropdownOpen) "⌃" else "⌄")
        dropdownDone.text = selected.size.toString() +
            " selected · Done"
        syncing = false
    }
    renderChips = {
        chipsBox.removeAllViews()
        for (i in selected.indices) {
            val index = i
            val model = selected[i]
            val row = LinearLayout(activity)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(dp(10), dp(4), dp(4), dp(4))
            row.minimumHeight = dp(44)
            row.background = glassRipple(index == focused)
            row.addView(modelIconView(model[0] + " " + model[1], 26))
            val label = text(model[0], 14,
                color(R.color.text_primary), "sans")
            label.isSingleLine = true
            label.ellipsize = TextUtils.TruncateAt.MIDDLE
            val labelParams = LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            labelParams.leftMargin = dp(10)
            labelParams.rightMargin = dp(12)
            row.addView(label, labelParams)
            if (model[2].isNotEmpty()) {
                try {
                    row.addView(text(formatTokens(model[2].toLong()), 12,
                        color(R.color.text_faint), "sans"))
                } catch (ignored: NumberFormatException) {
                }
            }
            val remove = text("✕", 15,
                color(R.color.text_faint), "sans")
            remove.gravity = Gravity.CENTER
            remove.setOnClickListener {
                selected.removeAt(index)
                if (focused == index) {
                    focused = if (selected.isEmpty()) -1
                        else minOf(index, selected.size - 1)
                } else if (focused > index) {
                    focused--
                }
                syncBoxes()
                renderChips()
                if (dropdownOpen) renderDropdown()
            }
            row.addView(remove, LinearLayout.LayoutParams(dp(40), dp(40)))
            row.setOnClickListener {
                focused = index
                syncBoxes()
                renderChips()
            }
            chipsBox.addView(row)
            if (i < selected.size - 1) {
                chipsBox.addView(listDivider())
            }
        }
        countView.text = selected.size.toString() + " model  " +
            (if (dropdownOpen) "⌃" else "⌄")
        dropdownDone.text = selected.size.toString() +
            " selected · Done"
    }
    var resetDropdownScroll = false
    renderDropdown = {
        // Render ulang tidak boleh mengembalikan list ke awal:
        // posisi scroll dipertahankan kecuali pencarian berubah.
        val keepScrollY = if (resetDropdownScroll)
            0 else dropdownScroll.scrollY
        resetDropdownScroll = false
        dropdownScroll.post { dropdownScroll.scrollTo(0, keepScrollY) }
        dropdownList.removeAllViews()
        if (fetching) {
            val loading = text("Fetching model list…", 14,
                color(R.color.text_muted), "sans")
            loading.setPadding(dp(6), dp(12), dp(6), dp(12))
            dropdownList.addView(loading)
        } else {
            val fetched = fetchedCache
            if (fetched != null && fetched.isEmpty()) {
                val empty = text("No models from the server", 14,
                    color(R.color.text_muted), "sans")
                empty.setPadding(dp(6), dp(12), dp(6), dp(12))
                dropdownList.addView(empty)
            } else if (fetched != null) {
                val chosenIds = HashSet<String>()
                for (model in selected) chosenIds.add(model[0])
                val query = modelSearch.text.toString().trim()
                    .lowercase(Locale.ROOT)
                var count = 0
                var matched = 0
                for (model in fetched) {
                    if (query.isNotEmpty() && !model[0]
                            .lowercase(Locale.ROOT).contains(query)) {
                        continue
                    }
                    matched++
                    if (count >= dropdownShown) continue
                    count++
                    val row = LinearLayout(activity)
                    row.orientation = LinearLayout.HORIZONTAL
                    row.gravity = Gravity.CENTER_VERTICAL
                    row.setPadding(dp(6), dp(4), dp(6), dp(4))
                    row.minimumHeight = dp(44)
                    row.setBackgroundResource(R.drawable.bg_row_ripple)
                    val check = CheckBox(activity)
                    check.isChecked = chosenIds.contains(model[0])
                    check.isClickable = false
                    row.addView(check, LinearLayout.LayoutParams(
                        dp(36), dp(40)))
                    row.addView(modelIconView(model[0], 26))
                    val label = text(model[0], 14,
                        color(R.color.text_primary), "sans")
                    label.isSingleLine = true
                    label.ellipsize = TextUtils.TruncateAt.MIDDLE
                    val labelParams = LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    labelParams.leftMargin = dp(10)
                    labelParams.rightMargin = dp(12)
                    row.addView(label, labelParams)
                    if (model[1].isNotEmpty()) {
                        try {
                            row.addView(text(
                                formatTokens(model[1].toLong()), 12,
                                color(R.color.text_faint), "sans"))
                        } catch (ignored: NumberFormatException) {
                        }
                    }
                    row.setOnClickListener {
                        var at = -1
                        for (i in selected.indices) {
                            if (selected[i][0] == model[0]) {
                                at = i
                                break
                            }
                        }
                        if (at >= 0) {
                            selected.removeAt(at)
                            check.isChecked = false
                            if (focused == at) {
                                focused = if (selected.isEmpty()) -1
                                    else minOf(at, selected.size - 1)
                            } else if (focused > at) {
                                focused--
                            }
                        } else {
                            selected.add(arrayOf(model[0], model[0],
                                model[1]))
                            check.isChecked = true
                            focused = selected.size - 1
                        }
                        // List tetap terbuka di posisi yang sama; hanya
                        // centang, chip hitungan, box model/context, dan
                        // daftar terpilih yang terupdate di tempat.
                        val keepFormY = formScroll?.scrollY ?: 0
                        syncBoxes()
                        renderChips()
                        formScroll?.let { fs ->
                            fs.post { fs.scrollTo(0, keepFormY) }
                        }
                    }
                    dropdownList.addView(row)
                    dropdownList.addView(listDivider())
                }
                if (matched > count) {
                    val more = text("Show more (" +
                        (matched - count) + " more)", 14,
                        color(R.color.accent), "sansm")
                    more.setPadding(dp(6), dp(12), dp(6), dp(12))
                    more.setOnClickListener {
                        dropdownShown += 60
                        renderDropdown()
                    }
                    dropdownList.addView(more)
                }
                if (matched == 0) {
                    val empty = text("No matching models", 14,
                        color(R.color.text_muted), "sans")
                    empty.setPadding(dp(6), dp(12), dp(6), dp(12))
                    dropdownList.addView(empty)
                }
            }
        }
    }
    modelSearch.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(
            s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(
            s: CharSequence?, a: Int, b: Int, c: Int) {
            dropdownShown = 60
            resetDropdownScroll = true
            renderDropdown()
        }
        override fun afterTextChanged(s: Editable?) {}
    })
    dropdownDone.setOnClickListener {
        dropdownOpen = false
        dropdown.visibility = View.GONE
        syncBoxes()
    }
    countView.setOnClickListener {
        dropdownOpen = !dropdownOpen
        dropdown.visibility = if (dropdownOpen)
            View.VISIBLE else View.GONE
        syncBoxes()
        if (!dropdownOpen) return@setOnClickListener
        if (fetchedCache != null) {
            renderDropdown()
            return@setOnClickListener
        }
        val url = baseUrl.text.toString().trim()
        if (url.isEmpty()) {
            activity.showSnackbar("Enter the Base URL first")
            dropdownOpen = false
            dropdown.visibility = View.GONE
            syncBoxes()
            return@setOnClickListener
        }
        fetching = true
        renderDropdown()
        Thread({
            try {
                val fetched = fetchProviderModels(url,
                    apiKey.text.toString().trim())
                ui.post {
                    fetching = false
                    fetchedCache = fetched
                    if (dropdownOpen) renderDropdown()
                }
            } catch (e: Exception) {
                ui.post {
                    fetching = false
                    activity.showSnackbar(
                        "Failed to fetch models: " + e.message)
                    if (dropdownOpen) renderDropdown()
                }
            }
        }, "provider-models").start()
    }
    // Ketik manual: cocok dengan model server -> context terisi.
    modelInput.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(
            s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(
            s: CharSequence?, a: Int, b: Int, c: Int) {
            val cache = fetchedCache
            if (syncing || cache == null) return
            val typed = s.toString().trim()
            for (model in cache) {
                if (model[0] == typed && model[1].isNotEmpty()) {
                    syncing = true
                    contextInput.setText(model[1])
                    syncing = false
                    break
                }
            }
        }
        override fun afterTextChanged(s: Editable?) {}
    })
    contextInput.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(
            s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(
            s: CharSequence?, a: Int, b: Int, c: Int) {
            if (syncing) return
            if (focused >= 0 && focused < selected.size
                && selected[focused][0] ==
                    modelInput.text.toString().trim()) {
                selected[focused][2] = s.toString().trim()
                renderChips()
            }
        }
        override fun afterTextChanged(s: Editable?) {}
    })
    val commitManual: () -> Unit = commit@{
        val typed = modelInput.text.toString().trim()
        if (typed.isEmpty()) return@commit
        for (i in selected.indices) {
            if (selected[i][0] == typed) {
                focused = i
                val ctx = contextInput.text.toString().trim()
                if (ctx.isNotEmpty()) selected[i][2] = ctx
                syncBoxes()
                renderChips()
                return@commit
            }
        }
        selected.add(arrayOf(typed, typed,
            contextInput.text.toString().trim()))
        focused = selected.size - 1
        syncBoxes()
        renderChips()
        if (dropdownOpen) renderDropdown()
    }
    addManual.setOnClickListener {
        if (modelInput.text.toString().trim().isEmpty()) {
            activity.showSnackbar("Type a model ID first")
            modelInput.requestFocus()
            return@setOnClickListener
        }
        commitManual()
    }
    syncBoxes()
    renderChips()

    val note: TextView = text("Saved to ~/.config/opencode/opencode.json" +
        " in your Ubuntu. The API key lives only in that file " +
        "and is sent nowhere except this provider.",
        12.5f, color(R.color.text_faint), "sans")
    note.setPadding(0, dp(14), 0, 0)
    box.addView(note)
    val save = primaryButton("Save provider")
    save.setOnClickListener save@{
        commitManual()
        val providerName = name.text.toString().trim()
        val id = idInput.text.toString().trim()
        val url = baseUrl.text.toString().trim()
        if (providerName.isEmpty()) {
            activity.showSnackbar("Provider name is required")
            return@save
        }
        if (!id.matches(Regex("[a-z0-9][a-z0-9-]*"))) {
            activity.showSnackbar(
                "Provider ID may only use lowercase letters, " +
                    "digits, and hyphens")
            return@save
        }
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            activity.showSnackbar("Base URL must start with https://")
            return@save
        }
        try {
            var config = readOpencodeConfig()
            if (config == null) config = LinkedHashMap()
            if (!config.containsKey("\$schema")) {
                config["\$schema"] = "https://opencode.ai/config.json"
            }
            val all = customProviders(config)
            if (all.containsKey(id) && id != existingId) {
                activity.showSnackbar("Provider ID " + id +
                    " is already taken")
                return@save
            }
            var oldProvider: MutableMap<String, Any?>? =
                if (existingId == null) null else all[existingId]
            if (oldProvider == null && existingId != null) {
                oldProvider = existing
            }
            val oldModels = if (oldProvider == null) null
                else Json.obj(oldProvider, "models")
            val models = LinkedHashMap<String, Any?>()
            for (fields in selected) {
                val modelId = fields[0].trim()
                if (modelId.isEmpty()) continue
                val oldModel = if (oldModels == null) null
                    else Json.obj(oldModels[modelId])
                val model: MutableMap<String, Any?> =
                    if (oldModel == null) LinkedHashMap()
                    else deepCopyJson(oldModel)
                        as MutableMap<String, Any?>
                model["name"] = if (fields[1].isEmpty())
                    modelId else fields[1]
                var limit = mutableJsonObj(model, "limit")
                if (limit == null) limit = LinkedHashMap()
                if (fields[2].isEmpty()) {
                    limit.remove("context")
                } else {
                    try {
                        limit["context"] = fields[2].toLong()
                    } catch (ignored: NumberFormatException) {
                    }
                }
                if (limit.isEmpty()) {
                    model.remove("limit")
                } else {
                    model["limit"] = limit
                }
                models[modelId] = model
            }
            if (models.isEmpty()) {
                activity.showSnackbar("Add at least one model")
                return@save
            }
            var providers = mutableJsonObj(config, "providers")
            if (providers == null) {
                providers = LinkedHashMap()
                config["providers"] = providers
            }
            if (existingId != null) {
                if (existingId != id) {
                    providers.remove(existingId)
                }
                mutableJsonObj(config, "provider")?.remove(existingId)
            }
            val provider: MutableMap<String, Any?> =
                if (oldProvider == null) LinkedHashMap()
                else deepCopyJson(oldProvider)
                    as MutableMap<String, Any?>
            provider.remove("options")
            provider["package"] =
                "@opencode/ai/providers/openai-compatible"
            provider["name"] = providerName
            val newSettings = LinkedHashMap<String, Any?>()
            if (oldProvider != null) {
                val oldOptions = Json.obj(oldProvider, "options")
                if (oldOptions != null) {
                    newSettings.putAll(deepCopyJson(oldOptions)
                        as Map<String, Any?>)
                }
                val oldSettings = Json.obj(oldProvider, "settings")
                if (oldSettings != null) {
                    newSettings.putAll(deepCopyJson(oldSettings)
                        as Map<String, Any?>)
                }
            }
            val savedKey = Json.str(newSettings, "apiKey", "") ?: ""
            newSettings["baseURL"] = url
            val key = apiKey.text.toString().trim()
            if (key.isNotEmpty()) {
                newSettings["apiKey"] = key
            } else if (savedKey.startsWith("{env:")) {
                newSettings["apiKey"] = savedKey
            } else {
                newSettings.remove("apiKey")
            }
            provider["settings"] = newSettings
            provider["models"] = models
            providers[id] = provider
            writeOpencodeConfig(config)
            sheet.dismiss()
            activity.showSnackbar("Provider " + providerName + " saved")
            restartOpencodeIfRunning()
        } catch (e: Exception) {
            activity.showSnackbar("Save failed: " + e.message)
        }
    }
    box.addView(save, buttonParams(dp(16)))
}
