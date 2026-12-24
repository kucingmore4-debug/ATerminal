package lauz.dev.ui.agents

import android.graphics.Color
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import lauz.dev.R
import lauz.dev.core.json.Json
import lauz.dev.data.acp.*
import lauz.dev.ui.common.BottomSheet
import java.util.Locale
import lauz.dev.ui.showSnackbar

// ---------- selector mode / model / effort ----------

internal fun AgentsController.configOption(
    category: String,
    vararg ids: String
): MutableMap<String, Any?>? {
    val options = AgentsController.configOptions ?: return null
    for (item in options) {
        @Suppress("UNCHECKED_CAST")
        val option = Json.obj(item) as? MutableMap<String, Any?> ?: continue
        if (category == Json.str(option, "category")) return option
        val id = Json.str(option, "id", "") ?: ""
        for (wanted in ids) {
            if (wanted == id) return option
        }
    }
    return null
}

internal fun AgentsController.configCurrentName(
    option: Map<String, Any?>?
): String? {
    if (option == null) return null
    val current = Json.str(option, "currentValue", "") ?: ""
    val options = Json.arr(option, "options")
    if (options != null) {
        for (item in options) {
            val choice = Json.obj(item) ?: continue
            val group = Json.arr(choice, "options")
            if (group != null) {
                for (sub in group) {
                    val subChoice = Json.obj(sub)
                    if (subChoice != null &&
                        current == Json.str(subChoice, "value")
                    ) {
                        return Json.str(subChoice, "name", current)
                    }
                }
            } else if (current == Json.str(choice, "value")) {
                return Json.str(choice, "name", current)
            }
        }
    }
    return current
}

internal fun AgentsController.effortOption(): MutableMap<String, Any?>? =
    configOption("thought_level", "effort", "thought_level", "reasoning_effort")

internal fun AgentsController.refreshSelectorButtons() {
    val modeBtn = modeButton ?: return
    val modelLbl = modelLabel!!
    val modelIcn = modelIcon!!
    val modelBtn = modelButton!!
    val thinkBtn = thinkButton!!
    val modeOption = configOption("mode", "mode", "agent")
    if (modeOption != null) {
        modeBtn.text = configCurrentName(modeOption)
    } else if (AgentsController.modes != null) {
        val modes = AgentsController.modes
        val current = Json.str(modes, "currentModeId", "Build") ?: "Build"
        var name = current
        val available = Json.arr(modes, "availableModes")
        if (available != null) {
            for (item in available) {
                val mode = Json.obj(item)
                if (mode != null && current == Json.str(mode, "id")) {
                    name = Json.str(mode, "name", current) ?: current
                }
            }
        }
        modeBtn.text = name
    }
    val modelOption = configOption("model", "model")
    if (modelOption != null) {
        modelLbl.text = configCurrentName(modelOption)
    } else if (AgentsController.models != null) {
        val models = AgentsController.models
        val current = Json.str(models, "currentModelId", "Model") ?: "Model"
        var name = current
        val available = Json.arr(models, "availableModels")
        if (available != null) {
            for (item in available) {
                val model = Json.obj(item)
                if (model != null && current == Json.str(model, "modelId")) {
                    name = Json.str(model, "name", current) ?: current
                }
            }
        }
        modelLbl.text = name
    }
    val activeAgent = AgentsController.activeAgent
    if (activeAgent != null) {
        var currentModel = ""
        val mo = configOption("model", "model")
        if (mo != null) {
            currentModel = (Json.str(mo, "currentValue", "") ?: "") + " " +
                configCurrentName(mo)
        } else if (AgentsController.models != null) {
            currentModel =
                Json.str(AgentsController.models, "currentModelId", "") ?: ""
        }
        val res = if (currentModel.trim().isEmpty()) {
            agentIconRes(activeAgent)
        } else {
            modelIconRes(currentModel + " " + activeAgent.id)
        }
        modelIcn.setColorFilter(0)
        if (res != 0) {
            modelIcn.setImageResource(res)
            modelIcn.visibility = View.VISIBLE
        } else if (currentModel.trim().isNotEmpty()) {
            modelIcn.setImageDrawable(letterAvatarDrawable(currentModel, 20))
            modelIcn.visibility = View.VISIBLE
        } else {
            modelIcn.visibility = View.GONE
        }
    }
    // Effort tampil menyatu di chip model ("Sonnet 5.6 High")
    // seperti chatbox referensi; pemilihnya baris Effort di
    // sheet Select model. Tombol Think terpisah tidak dipakai.
    val effort = effortOption()
    thinkBtn.visibility = View.GONE
    if (effort != null) {
        val effortName = configCurrentName(effort)
        if (!effortName.isNullOrEmpty() &&
            modelLbl.text.isNotEmpty() &&
            !modelLbl.text.endsWith(effortName)
        ) {
            modelLbl.text = modelLbl.text.toString() + " " + effortName
        }
    }
    val client = AgentsController.client
    val ready = !AgentsController.starting && client != null &&
        !client.isClosed() && AgentsController.sessionId != null
    val alpha = if (ready) 1f else 0.45f
    modeBtn.alpha = alpha
    modelBtn.alpha = alpha
    thinkBtn.alpha = alpha
    if (AgentsController.starting) {
        modeBtn.text = "Mode"
        modelLbl.text = "Model"
    }
}

internal fun AgentsController.showModePicker() {
    if (AgentsController.starting || AgentsController.sessionId == null) {
        activity.showSnackbar(
            "Setting up " +
                (AgentsController.activeAgent?.name ?: "agent") +
                "… hang on a moment"
        )
        return
    }
    val option = configOption("mode", "mode", "agent")
    if (option != null) {
        showConfigPicker(option, "Mode")
        return
    }
    val modes = AgentsController.modes
    if (modes == null) {
        activity.showSnackbar("Modes aren't available from this agent yet")
        return
    }
    val choices = ArrayList<Choice>()
    val available = Json.arr(modes, "availableModes")
    if (available != null) {
        for (item in available) {
            val mode = Json.obj(item) ?: continue
            choices.add(
                Choice(
                    Json.str(mode, "id", "") ?: "",
                    Json.str(mode, "name", Json.str(mode, "id", "")) ?: "",
                    Json.str(mode, "description", "") ?: "",
                    ""
                )
            )
        }
    }
    showChoiceSheet("Mode", choices, Json.str(modes, "currentModeId"), false) { modeId ->
        @Suppress("UNCHECKED_CAST")
        (modes as? MutableMap<String, Any?>)?.put("currentModeId", modeId)
        refreshSelectorButtons()
        val client = AgentsController.client
        val sessionId = AgentsController.sessionId
        if (client != null && sessionId != null) {
            client.request(
                "session/set_mode",
                Json.map("sessionId", sessionId, "modeId", modeId),
                simpleCallback("Mode")
            )
        }
    }
}

internal fun AgentsController.showThinkPicker() {
    if (AgentsController.starting || AgentsController.sessionId == null) {
        activity.showSnackbar(
            "Setting up " +
                (AgentsController.activeAgent?.name ?: "agent") +
                "… hang on a moment"
        )
        return
    }
    val effort = effortOption()
    if (effort == null) {
        activity.showSnackbar("This model has no Think/effort options")
        return
    }
    showConfigPicker(effort, "Think")
}

internal fun AgentsController.showModelPicker() {
    showModelSheet()
}

internal fun AgentsController.modelGroup(
    id: String,
    name: String,
    groupName: String?
): String {
    val lower = (id + " " + name).lowercase(Locale.getDefault())
    if (lower.contains("free")) return "Free"
    if (!groupName.isNullOrEmpty()) return groupName
    val slash = id.indexOf('/')
    if (slash > 0) {
        val prefix = id.substring(0, slash)
        return prefix.substring(0, 1).uppercase(Locale.getDefault()) +
            prefix.substring(1)
    }
    return "Model"
}

internal fun AgentsController.simpleCallback(what: String): AcpClient.Callback =
    object : AcpClient.Callback {
        override fun onResult(result: Map<String, Any?>) {
            ui.post {
                val options = Json.arr(result, "configOptions")
                if (options != null) AgentsController.configOptions = options
                refreshSelectorButtons()
            }
        }

        override fun onError(code: Int, message: String, data: Any?) {
            ui.post {
                activity.showSnackbar(what + " couldn't be changed: " + message)
            }
        }
    }

internal fun AgentsController.showConfigPicker(option: MutableMap<String, Any?>) {
    showConfigPicker(option, Json.str(option, "name", "Select") ?: "Select")
}

internal fun AgentsController.showConfigPicker(
    option: MutableMap<String, Any?>,
    title: String
) {
    val isModel = "Model" == title
    val choices = ArrayList<Choice>()
    val options = Json.arr(option, "options")
    if (options != null) {
        for (item in options) {
            val choice = Json.obj(item) ?: continue
            val group = Json.arr(choice, "options")
            if (group != null) {
                val groupName = Json.str(choice, "name", "") ?: ""
                for (sub in group) {
                    val subChoice = Json.obj(sub) ?: continue
                    val value = Json.str(subChoice, "value", "") ?: ""
                    val name = Json.str(subChoice, "name", value) ?: value
                    choices.add(
                        Choice(
                            value, name,
                            Json.str(subChoice, "description", "") ?: "",
                            if (isModel) modelGroup(value, name, groupName) else ""
                        )
                    )
                }
            } else {
                val value = Json.str(choice, "value", "") ?: ""
                val name = Json.str(choice, "name", value) ?: value
                choices.add(
                    Choice(
                        value, name,
                        Json.str(choice, "description", "") ?: "",
                        if (isModel) modelGroup(value, name, "") else ""
                    )
                )
            }
        }
    }
    val configId = Json.str(option, "id", "") ?: ""
    showChoiceSheet(title, choices, Json.str(option, "currentValue"), isModel) { value ->
        option["currentValue"] = value
        refreshSelectorButtons()
        val client = AgentsController.client
        val sessionId = AgentsController.sessionId
        if (client != null && sessionId != null) {
            client.request(
                "session/set_config_option",
                Json.map(
                    "sessionId", sessionId,
                    "configId", configId, "value", value
                ),
                simpleCallback(title)
            )
        }
    }
}

// ---------- pilihan untuk sheet Select model ----------

internal fun AgentsController.configChoices(
    option: MutableMap<String, Any?>,
    isModel: Boolean
): List<Choice> {
    val choices = ArrayList<Choice>()
    val options = Json.arr(option, "options") ?: return choices
    for (item in options) {
        val choice = Json.obj(item) ?: continue
        val group = Json.arr(choice, "options")
        if (group != null) {
            val groupName = Json.str(choice, "name", "") ?: ""
            for (sub in group) {
                val subChoice = Json.obj(sub) ?: continue
                val value = Json.str(subChoice, "value", "") ?: ""
                val name = Json.str(subChoice, "name", value) ?: value
                choices.add(
                    Choice(
                        value, name,
                        Json.str(subChoice, "description", "") ?: "",
                        if (isModel) modelGroup(value, name, groupName) else ""
                    )
                )
            }
        } else {
            val value = Json.str(choice, "value", "") ?: ""
            val name = Json.str(choice, "name", value) ?: value
            choices.add(
                Choice(
                    value, name,
                    Json.str(choice, "description", "") ?: "",
                    if (isModel) modelGroup(value, name, "") else ""
                )
            )
        }
    }
    return choices
}

internal fun AgentsController.applyConfigChoice(
    option: MutableMap<String, Any?>,
    title: String,
    value: String
) {
    option["currentValue"] = value
    refreshSelectorButtons()
    val client = AgentsController.client
    val sessionId = AgentsController.sessionId
    if (client != null && sessionId != null) {
        client.request(
            "session/set_config_option",
            Json.map(
                "sessionId", sessionId,
                "configId", Json.str(option, "id", "") ?: "",
                "value", value
            ),
            simpleCallback(title)
        )
    }
}

internal fun AgentsController.modelChoices(): List<Choice> {
    val option = configOption("model", "model")
    if (option != null) return configChoices(option, true)
    val choices = ArrayList<Choice>()
    val available = Json.arr(AgentsController.models, "availableModels")
        ?: return choices
    for (item in available) {
        val model = Json.obj(item) ?: continue
        val id = Json.str(model, "modelId", "") ?: ""
        val name = Json.str(model, "name", id) ?: id
        choices.add(
            Choice(
                id, name,
                Json.str(model, "description", "") ?: "",
                modelGroup(id, name, "")
            )
        )
    }
    return choices
}

internal fun AgentsController.applyModelChoice(modelId: String) {
    val option = configOption("model", "model")
    if (option != null) {
        applyConfigChoice(option, "Model", modelId)
        return
    }
    val models = AgentsController.models ?: return
    @Suppress("UNCHECKED_CAST")
    (models as? MutableMap<String, Any?>)?.put("currentModelId", modelId)
    refreshSelectorButtons()
    val client = AgentsController.client
    val sessionId = AgentsController.sessionId
    if (client != null && sessionId != null) {
        client.request(
            "session/set_model",
            Json.map("sessionId", sessionId, "modelId", modelId),
            simpleCallback("Model")
        )
    }
}

internal fun AgentsController.modeChoices(): List<Choice> {
    val choices = ArrayList<Choice>()
    val available = Json.arr(AgentsController.modes, "availableModes")
        ?: return choices
    for (item in available) {
        val mode = Json.obj(item) ?: continue
        choices.add(
            Choice(
                Json.str(mode, "id", "") ?: "",
                Json.str(mode, "name", Json.str(mode, "id", "")) ?: "",
                Json.str(mode, "description", "") ?: "",
                ""
            )
        )
    }
    return choices
}

internal fun AgentsController.applyModeChoice(modeId: String) {
    val modes = AgentsController.modes ?: return
    @Suppress("UNCHECKED_CAST")
    (modes as? MutableMap<String, Any?>)?.put("currentModeId", modeId)
    refreshSelectorButtons()
    val client = AgentsController.client
    val sessionId = AgentsController.sessionId
    if (client != null && sessionId != null) {
        client.request(
            "session/set_mode",
            Json.map("sessionId", sessionId, "modeId", modeId),
            simpleCallback("Mode")
        )
    }
}
