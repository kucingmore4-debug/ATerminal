package lauz.dev.ui.agents

import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import java.util.concurrent.TimeUnit
import lauz.dev.R
import lauz.dev.core.json.Json
import lauz.dev.ui.common.BottomSheet
import lauz.dev.ui.font

// ---------- elicitation (question dari agent) ----------

@Throws(Exception::class)
internal fun AgentsController.handleElicitation(
    params: Map<String, Any?>
): Any? {
    val elicitation = AgentsController.Elicitation()
    elicitation.params = params
    val head: Boolean
    synchronized(AgentsController.elicitationQueue) {
        AgentsController.elicitationQueue.add(elicitation)
        AgentsController.pendingElicitation =
            AgentsController.elicitationQueue.peek()
        head = AgentsController.pendingElicitation == elicitation
    }
    if (head) ui.post { showElicitationSheet(params) }
    elicitation.latch.await(30, TimeUnit.MINUTES)
    val next: AgentsController.Elicitation?
    synchronized(AgentsController.elicitationQueue) {
        AgentsController.elicitationQueue.remove(elicitation)
        AgentsController.pendingElicitation =
            AgentsController.elicitationQueue.peek()
        next = AgentsController.pendingElicitation
    }
    ui.post {
        elicitation.sheet?.dismiss()
        if (elicitationSheet == elicitation.sheet) {
            elicitationSheet = null
        }
        if (next != null && next.sheet == null) {
            showElicitationSheet(next.params)
        }
    }
    return elicitation.result ?: Json.map("action", "cancel")
}

internal fun AgentsController.resolveElicitation(
    result: Map<String, Any?>
) {
    val elicitation: AgentsController.Elicitation
    synchronized(AgentsController.elicitationQueue) {
        val head = AgentsController.elicitationQueue.peek()
        if (head == null || head.resolved) return
        head.resolved = true
        elicitation = head
    }
    elicitation.result = result
    elicitation.latch.countDown()
}

internal fun AgentsController.cancelAllElicitations() {
    val all: List<AgentsController.Elicitation>
    synchronized(AgentsController.elicitationQueue) {
        all = ArrayList(AgentsController.elicitationQueue)
        for (elicitation in all) {
            if (!elicitation.resolved) {
                elicitation.resolved = true
                elicitation.result = Json.map("action", "cancel")
            }
        }
    }
    for (elicitation in all) elicitation.latch.countDown()
}

internal class ElicitField {
    var key: String = ""
    var required: Boolean = false
    lateinit var value: () -> Any?
    lateinit var filled: () -> Boolean
}

internal fun AgentsController.showElicitationSheet(
    params: Map<String, Any?>?
) {
    val mode = Json.str(params, "mode", "form") ?: "form"
    val message = Json.str(params, "message", "") ?: ""
    val sheet = BottomSheet(activity, 0.72f)
    elicitationSheet = sheet
    synchronized(AgentsController.elicitationQueue) {
        AgentsController.pendingElicitation?.sheet = sheet
    }
    sheet.setOnDismiss {
        elicitationSheet = null
        resolveElicitation(Json.map("action", "cancel"))
    }
    val box = sheet.scrollContent(16)
    val agentName = AgentsController.activeAgent?.name ?: "Agent"
    box.addView(text(agentName + " is asking", 13f,
        color(R.color.accent), "sansm"))
    var childTitle = childSessionTitle(params)
    if (childTitle.isEmpty()) {
        childTitle = childSessionTitle(Json.obj(params, "toolCall"))
    }
    if (childTitle.isNotEmpty()) {
        val child = text("Sub-agent: " + childTitle, 12f,
            color(R.color.text_faint), "sansm")
        child.setPadding(0, dp(4f), 0, 0)
        box.addView(child)
    }
    if (message.isNotEmpty()) {
        val messageView = markdownView(message, 16f,
            color(R.color.text_primary))
        val messageParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        messageParams.topMargin = dp(6f)
        box.addView(messageView, messageParams)
    }
    if ("url" == mode) {
        val url = Json.str(params, "url", "") ?: ""
        var host: String? = ""
        try {
            host = Uri.parse(url).host
        } catch (ignored: Exception) {
        }
        if (!host.isNullOrEmpty()) {
            val hostView = text(host, 13f,
                color(R.color.text_faint), "sansm")
            hostView.setPadding(0, dp(12f), 0, 0)
            box.addView(hostView)
        }
        val urlView = text(url, 13f,
            color(R.color.text_muted), "mono")
        urlView.setTextIsSelectable(true)
        urlView.setPadding(0, dp(4f), 0, 0)
        box.addView(urlView)
        val open = primaryButton("Open")
        open.setOnClickListener {
            resolveElicitation(Json.map("action", "accept"))
            sheet.dismiss()
            try {
                activity.startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse(url)))
            } catch (e: Exception) {
                addSystemEntry("Couldn't open URL: " + url)
                renderChat()
            }
        }
        box.addView(open, buttonParams(dp(20f)))
        addElicitationDeclineCancel(box, sheet)
        sheet.show()
        return
    }
    val schema = Json.obj(params, "requestedSchema")
    val properties = if (schema == null) null
        else Json.obj(schema, "properties")
    val requiredList = if (schema == null) null
        else Json.arr(schema, "required")
    val required = HashSet<String>()
    if (requiredList != null) {
        for (item in requiredList) required.add(item.toString())
    }
    val fields = ArrayList<ElicitField>()
    if (properties != null) {
        for ((key, entryValue) in properties) {
            if (key.endsWith("_custom") && properties.containsKey(
                    key.substring(0, key.length - 7))) {
                continue
            }
            var prop = Json.obj(entryValue)
            if (prop == null) prop = Json.map()
            fields.add(elicitField(box, key, prop,
                required.contains(key)))
            if (properties.containsKey(key + "_custom")) {
                val custom = input("Other answer (optional)")
                val customParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT)
                customParams.topMargin = dp(8f)
                box.addView(custom, customParams)
                val customField = ElicitField()
                customField.key = key + "_custom"
                customField.required = false
                customField.value = {
                    val value = custom.text.toString().trim()
                    if (value.isEmpty()) null else value
                }
                customField.filled = { true }
                fields.add(customField)
            }
        }
    }
    val error = text("", 13f, 0xFFF87171.toInt(), "sans")
    error.setPadding(0, dp(12f), 0, 0)
    error.visibility = View.GONE
    box.addView(error)
    val send = primaryButton("Send")
    send.setOnClickListener {
        val content = LinkedHashMap<String, Any?>()
        for (field in fields) {
            if (field.required && !field.filled()) {
                error.text = "Fill in the required field first: " + field.key
                error.visibility = View.VISIBLE
                return@setOnClickListener
            }
            val value = field.value()
            if (value != null) content[field.key] = value
        }
        resolveElicitation(Json.map("action", "accept",
            "content", content))
        sheet.dismiss()
    }
    box.addView(send, buttonParams(dp(18f)))
    addElicitationDeclineCancel(box, sheet)
    sheet.show()
}

internal fun AgentsController.addElicitationDeclineCancel(
    box: LinearLayout,
    sheet: BottomSheet
) {
    val decline = secondaryButton("Decline")
    decline.setOnClickListener {
        resolveElicitation(Json.map("action", "decline"))
        sheet.dismiss()
    }
    box.addView(decline, buttonParams(dp(10f)))
    val cancel = secondaryButton("Cancel")
    cancel.setOnClickListener {
        resolveElicitation(Json.map("action", "cancel"))
        sheet.dismiss()
    }
    box.addView(cancel, buttonParams(dp(10f)))
}

internal fun AgentsController.elicitField(
    box: LinearLayout,
    key: String,
    prop: Map<String, Any?>,
    required: Boolean
): ElicitField {
    val field = ElicitField()
    field.key = key
    field.required = required
    val title = Json.str(prop, "title", key) ?: key
    val label = text(title + if (required) " *" else "", 14.5f,
        color(R.color.text_primary), "sansm")
    label.setPadding(0, dp(12f), 0, 0)
    box.addView(label)
    val description = Json.str(prop, "description", "") ?: ""
    if (description.isNotEmpty()) {
        val desc = text(description, 12.5f,
            color(R.color.text_muted), "sans")
        desc.setPadding(0, dp(3f), 0, 0)
        box.addView(desc)
    }
    val type = Json.str(prop, "type", "") ?: ""
    val defaultValue = prop["default"]
    val options = elicitOptions(prop)
    if (options.isNotEmpty() && "array" != type) {
        val group = RadioGroup(activity)
        group.setPadding(0, dp(6f), 0, 0)
        var chosen: Any? = null
        for (option in options) {
            val radio = RadioButton(activity)
            radio.text = option[1].toString()
            radio.setTextColor(color(R.color.text_primary))
            radio.textSize = 14.5f
            radio.typeface = activity.font("sans")
            radio.minHeight = dp(48f)
            radio.setBackgroundResource(R.drawable.bg_row_ripple)
            if (option[2] != null && option[2].toString().isNotEmpty()) {
                radio.text = "${option[1]}\n${option[2]}"
            }
            val value = option[0]
            if (value != null && value == defaultValue) {
                radio.isChecked = true
                chosen = value
            }
            radio.setOnClickListener { chosen = value }
            group.addView(radio)
        }
        box.addView(group)
        field.value = { chosen }
        field.filled = { chosen != null }
        return field
    }
    if ("array" == type) {
        val items = Json.obj(prop, "items")
        val itemOptions = if (items == null) ArrayList()
            else elicitOptions(items)
        if (itemOptions.isNotEmpty()) {
            val chosen = ArrayList<Any?>()
            if (defaultValue is List<*>) {
                for (item in defaultValue) chosen.add(item)
            }
            for (option in itemOptions) {
                val check = CheckBox(activity)
                check.text = option[1].toString()
                check.setTextColor(color(R.color.text_primary))
                check.textSize = 14.5f
                check.typeface = activity.font("sans")
                check.minHeight = dp(48f)
                check.setBackgroundResource(R.drawable.bg_row_ripple)
                val value = option[0]
                check.isChecked = chosen.contains(value)
                check.setOnCheckedChangeListener { _, checked ->
                    if (checked) {
                        if (!chosen.contains(value)) chosen.add(value)
                    } else {
                        chosen.remove(value)
                    }
                }
                box.addView(check)
            }
            field.value = { ArrayList(chosen) }
            field.filled = { chosen.isNotEmpty() }
            return field
        }
    }
    if ("boolean" == type) {
        val toggle = Switch(activity)
        toggle.text = title
        toggle.setTextColor(color(R.color.text_primary))
        toggle.textSize = 14.5f
        toggle.typeface = activity.font("sans")
        toggle.minHeight = dp(48f)
        toggle.isChecked = defaultValue == true
        box.addView(toggle)
        label.visibility = View.GONE
        field.value = { toggle.isChecked }
        field.filled = { true }
        return field
    }
    val numeric = "number" == type || "integer" == type
    val format = Json.str(prop, "format", "") ?: ""
    val edit = input(if (format.isEmpty()) title
        else title + " (" + format + ")")
    if (numeric) {
        edit.inputType = InputType.TYPE_CLASS_NUMBER or
            InputType.TYPE_NUMBER_FLAG_SIGNED or
            (if ("number" == type)
                InputType.TYPE_NUMBER_FLAG_DECIMAL else 0)
    } else if ("email" == format) {
        edit.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
    }
    if (defaultValue != null) {
        edit.setText(defaultValue.toString())
    }
    val editParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT)
    editParams.topMargin = dp(8f)
    box.addView(edit, editParams)
    field.value = {
        val value = edit.text.toString().trim()
        when {
            value.isEmpty() -> null
            "integer" == type -> try {
                value.toLong()
            } catch (e: NumberFormatException) {
                value
            }
            "number" == type -> try {
                value.toDouble()
            } catch (e: NumberFormatException) {
                value
            }
            else -> value
        }
    }
    field.filled = { edit.text.toString().trim().isNotEmpty() }
    return field
}

/** Opsi pilihan {value, label, description} dari enum/oneOf/anyOf. */
internal fun AgentsController.elicitOptions(
    prop: Map<String, Any?>
): List<Array<Any?>> {
    val options = ArrayList<Array<Any?>>()
    val enumValues = Json.arr(prop, "enum")
    if (enumValues != null) {
        val names = Json.arr(prop, "enumNames")
        for (i in enumValues.indices) {
            val value = enumValues[i]
            val label = if (names != null && i < names.size)
                names[i].toString() else value.toString()
            options.add(arrayOf(value, label, null))
        }
        return options
    }
    for (key in arrayOf("oneOf", "anyOf")) {
        val variants = Json.arr(prop, key) ?: continue
        for (item in variants) {
            val variant = Json.obj(item) ?: continue
            var value = variant["const"]
            if (value == null) value = Json.str(variant, "title", "")
            options.add(arrayOf(value,
                Json.str(variant, "title", value.toString())
                    ?: value.toString(),
                Json.str(variant, "description", "") ?: ""))
        }
        if (options.isNotEmpty()) return options
    }
    return options
}
