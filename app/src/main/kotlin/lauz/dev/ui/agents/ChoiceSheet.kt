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

internal class Choice(
    val id: String,
    val name: String,
    desc: String?,
    group: String?
) {
    val desc: String = desc ?: ""
    val group: String = group ?: ""
    var extra: String = ""
}

/** Picker sheet persis mockup: judul, subtitle agent, search, grup. */
internal fun AgentsController.showChoiceSheet(
    title: String,
    choices: List<Choice>,
    currentId: String?,
    searchable: Boolean,
    handler: (String) -> Unit
) {
    val sheet = BottomSheet(activity, if (searchable) 0.86f else 0.62f)
    val box = LinearLayout(activity)
    box.orientation = LinearLayout.VERTICAL
    box.setPadding(dp(18f), dp(6f), dp(18f), dp(12f))
    sheet.content().addView(
        box, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    )

    val titleRow = LinearLayout(activity)
    titleRow.orientation = LinearLayout.HORIZONTAL
    titleRow.gravity = Gravity.CENTER_VERTICAL
    val titleView = text(title, 21f, color(R.color.text_primary), "sansm")
    titleRow.addView(
        titleView, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        )
    )
    val close = text("✕", 16f, color(R.color.text_muted), "sans")
    close.gravity = Gravity.CENTER
    close.setBackgroundResource(R.drawable.bg_icon_circle)
    close.setOnClickListener { sheet.dismiss() }
    titleRow.addView(close, LinearLayout.LayoutParams(dp(40f), dp(40f)))
    box.addView(titleRow)

    val activeAgent = AgentsController.activeAgent
    if (activeAgent != null) {
        val subRow = LinearLayout(activity)
        subRow.orientation = LinearLayout.HORIZONTAL
        subRow.gravity = Gravity.CENTER_VERTICAL
        val subParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        subParams.topMargin = dp(6f)
        subRow.addView(agentIconView(activeAgent, 24))
        val sub = text(activeAgent.name, 15f, color(R.color.text_muted), "sans")
        val subTextParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        subTextParams.leftMargin = dp(8f)
        subRow.addView(sub, subTextParams)
        box.addView(subRow, subParams)
    }

    val search: EditText? = if (searchable) {
        input("Search models").also { field ->
            setSearchIcon(field)
            field.background = glass(
                AgentsController.GLASS_DEEP,
                AgentsController.GLASS_BORDER, 14f
            )
            val searchParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48f)
            )
            searchParams.topMargin = dp(10f)
            box.addView(field, searchParams)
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
    box.addView(scroll, scrollParams)
    sheet.registerScrollable(scroll)

    lateinit var render: () -> Unit
    render = {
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
                if ("Model" == title) {
                    groupRow.addView(modelIconView(choice.group, 18))
                }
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
            list.addView(
                choiceRow(choice, choice.id == currentId, title) {
                    sheet.dismiss()
                    handler(choice.id)
                }
            )
        }
        if (shown == 0) {
            val empty = text(
                if (choices.isEmpty()) {
                    "This agent offers no options."
                } else {
                    "No matches."
                },
                14f, color(R.color.text_muted), "sans"
            )
            empty.setPadding(dp(4f), dp(20f), 0, dp(20f))
            list.addView(empty)
        }
    }
    if (search != null) {
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(
                s: CharSequence?, start: Int, count: Int, after: Int
            ) {
            }

            override fun onTextChanged(
                s: CharSequence?, start: Int, before: Int, count: Int
            ) {
                render()
            }

            override fun afterTextChanged(s: Editable?) {}
        })
        search.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) sheet.expandFull()
        }
    }
    render()
    sheet.show()
}

internal fun AgentsController.choiceRow(
    choice: Choice,
    selected: Boolean,
    title: String,
    action: () -> Unit
): View {
    val row = LinearLayout(activity)
    row.orientation = LinearLayout.HORIZONTAL
    row.gravity = Gravity.CENTER_VERTICAL
    row.setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
    row.minimumHeight = dp(48f)
    row.background = glassRipple(selected)
    // Icon: logo model asli untuk model, inisial/lampu untuk lain.
    val circle = FrameLayout(activity)
    circle.setBackgroundResource(R.drawable.bg_icon_circle)
    if ("Model" == title) {
        val icon: ImageView = modelIconView(
            choice.id + " " + choice.name + " " + choice.group, 26
        )
        val iconParams = FrameLayout.LayoutParams(dp(26f), dp(26f))
        iconParams.gravity = Gravity.CENTER
        circle.addView(icon, iconParams)
    } else {
        if ("Think" == title) {
            val bulb = iconView(
                R.drawable.ic_lightbulb, color(R.color.accent), 24
            )
            val bulbParams = FrameLayout.LayoutParams(dp(24f), dp(24f))
            bulbParams.gravity = Gravity.CENTER
            circle.addView(bulb, bulbParams)
        } else {
            val glyph = text(
                if (choice.name.isEmpty()) {
                    "?"
                } else {
                    choice.name.substring(0, 1)
                        .uppercase(Locale.getDefault())
                },
                17f, color(R.color.accent), "sansm"
            )
            glyph.gravity = Gravity.CENTER
            circle.addView(
                glyph, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
    }
    row.addView(circle, LinearLayout.LayoutParams(dp(38f), dp(38f)))

    val texts = LinearLayout(activity)
    texts.orientation = LinearLayout.VERTICAL
    val textsParams = LinearLayout.LayoutParams(
        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
    )
    textsParams.leftMargin = dp(14f)
    textsParams.rightMargin = dp(10f)
    val nameRow = LinearLayout(activity)
    nameRow.orientation = LinearLayout.HORIZONTAL
    nameRow.gravity = Gravity.CENTER_VERTICAL
    val name = text(choice.name, 15f, color(R.color.text_primary), "sans")
    name.maxLines = 1
    name.ellipsize = TextUtils.TruncateAt.END
    nameRow.addView(
        name, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        )
    )
    val free = (choice.id + " " + choice.name)
        .lowercase(Locale.getDefault()).contains("free")
    if (free) {
        val freeBadge = text("Free", 11.5f, color(R.color.accent_2), "sansm")
        freeBadge.setBackgroundResource(R.drawable.bg_badge_free)
        freeBadge.setPadding(dp(9f), dp(3f), dp(9f), dp(3f))
        val badgeParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        badgeParams.leftMargin = dp(8f)
        nameRow.addView(freeBadge, badgeParams)
    }
    texts.addView(nameRow)
    if (choice.desc.isNotEmpty()) {
        val desc = text(choice.desc, 12.5f, color(R.color.text_faint), "sans")
        desc.maxLines = 1
        desc.ellipsize = TextUtils.TruncateAt.END
        texts.addView(desc)
    }
    row.addView(texts, textsParams)

    if (selected) {
        val check = text("✓", 17f, Color.WHITE, "sansm")
        check.gravity = Gravity.CENTER
        check.setBackgroundResource(R.drawable.bg_check_circle)
        row.addView(check, LinearLayout.LayoutParams(dp(28f), dp(28f)))
    }
    row.setOnClickListener { action() }
    val params = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )
    params.bottomMargin = dp(4f)
    row.layoutParams = params
    return row
}
