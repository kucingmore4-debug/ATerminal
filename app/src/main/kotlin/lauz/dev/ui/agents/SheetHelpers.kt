package lauz.dev.ui.agents

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import lauz.dev.R
import lauz.dev.ui.MainActivity
import lauz.dev.ui.common.BottomSheet
import lauz.dev.ui.font

// ---------- sheet helpers ----------

internal fun AgentsController.input(hint: String): EditText {
    val input = EditText(activity)
    input.hint = hint
    input.setTextColor(color(R.color.text_primary))
    input.setHintTextColor(color(R.color.text_faint))
    input.background = glass(AgentsController.GLASS_DEEP,
        AgentsController.GLASS_BORDER, 14)
    input.setPadding(dp(12), dp(10), dp(12), dp(10))
    input.textSize = 14f
    input.typeface = activity.font("sans")
    input.isSingleLine = true
    return input
}

internal fun AgentsController.primaryButton(label: String): Button {
    val button = Button(activity)
    button.text = label
    button.isAllCaps = false
    button.setTextColor(Color.WHITE)
    button.textSize = 14.5f
    button.typeface = activity.font("sansm")
    button.background = RippleDrawable(
        ColorStateList.valueOf(0x33FFFFFF),
        glass(AgentsController.ACCENT, 0x33FFFFFF, 14),
        glass(0xFFFFFFFF.toInt(), 0, 14))
    return button
}

internal fun AgentsController.secondaryButton(label: String): Button {
    val button = Button(activity)
    button.text = label
    button.isAllCaps = false
    button.setTextColor(color(R.color.text_primary))
    button.textSize = 14f
    button.typeface = activity.font("sans")
    button.background = glassRipple(false)
    return button
}

internal fun AgentsController.buttonParams(
    topMargin: Int
): LinearLayout.LayoutParams {
    val params = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
    params.topMargin = maxOf(dp(6), topMargin - dp(4))
    return params
}

internal fun AgentsController.showConfirm(
    title: String, message: String, action: Runnable
) {
    val dialog = BottomSheet(activity, 0.42f)
    val box = dialog.scrollContent(16)
    box.addView(text(title, 17, color(R.color.text_primary), "sansm"))
    val body = text(message, 14, color(R.color.text_muted), "sans")
    body.setPadding(0, dp(8), 0, 0)
    box.addView(body)
    val confirm = primaryButton("Delete")
    confirm.setOnClickListener {
        dialog.dismiss()
        action.run()
    }
    box.addView(confirm, buttonParams(dp(18)))
    val cancel = secondaryButton("Cancel")
    cancel.setOnClickListener { dialog.dismiss() }
    box.addView(cancel, buttonParams(dp(10)))
    dialog.show()
}
