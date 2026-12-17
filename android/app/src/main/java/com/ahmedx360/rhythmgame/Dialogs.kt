package com.ahmedx360.rhythmgame

import android.app.Activity
import android.app.Dialog
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView

/** Bottom sheets and centred pop-ups in the app's style. */
internal class ModernDialog(
    private val activity: Activity,
    private val ui: ArcadeUi,
    title: String,
    message: String? = null,
    private val centered: Boolean = false
) {
    val dialog = Dialog(activity)
    val content: LinearLayout = ui.column()
    private val panel: LinearLayout = ui.column()

    init {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        panel.setPadding(ui.dp(20f), ui.dp(12f), ui.dp(20f), ui.dp(20f))
        panel.background = ui.rounded(0xFF191430.toInt(), 28f, ArcadeUi.OUTLINE)
        if (!centered) {
            panel.addView(View(activity).apply { background = ui.rounded(0x55FFFFFF, 3f) },
                LinearLayout.LayoutParams(ui.dp(40f), ui.dp(4f)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = ui.dp(12f)
                })
        }
        val header = ui.row()
        header.addView(ui.text(title, 20f, ArcadeUi.WHITE, true), ui.weighted())
        header.addView(
            ui.iconButton(R.drawable.ic_close, "Close", ArcadeUi.MUTED) { dialog.cancel() },
            LinearLayout.LayoutParams(ui.dp(40f), ui.dp(40f))
        )
        panel.addView(header, ui.block())
        if (message != null) {
            panel.addView(ui.text(message, 14f, ArcadeUi.MUTED), ui.block(top = 4f, bottom = 4f))
        }
        panel.addView(content, ui.block(top = 8f))
    }

    fun add(view: View, top: Float = 0f): ModernDialog {
        content.addView(view, ui.block(top = top, bottom = 4f))
        return this
    }

    /** A full-width button that closes the dialog before running [action]. */
    fun action(
        label: String,
        style: ButtonStyle = ButtonStyle.SECONDARY,
        action: () -> Unit = {}
    ): ModernDialog = add(ui.button(label, {
        dialog.dismiss()
        action()
    }, style = style), 6f)

    fun show(): Dialog {
        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            addView(panel)
        }
        dialog.setContentView(scroll)
        dialog.setCanceledOnTouchOutside(true)
        val window = dialog.window ?: return dialog.also { it.show() }
        window.setBackgroundDrawable(ColorDrawable(0))
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(0.65f)
        window.setWindowAnimations(if (centered) R.style.PopAnimation else R.style.SheetAnimation)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        window.setGravity(if (centered) Gravity.CENTER else Gravity.BOTTOM)
        // Keep the game full screen while the dialog has focus.
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = activity.window.decorView.systemUiVisibility
        dialog.show()
        val screen = activity.resources.displayMetrics.widthPixels
        window.setLayout(
            minOf(screen - ui.dp(if (centered) 40f else 0f), ui.dp(480f)),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        return dialog
    }
}
