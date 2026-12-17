package com.ahmedx360.rhythmgame

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The single content view of the activity. Screens are swapped inside it so
 * that navigation can be animated, and short messages are shown on top.
 */
internal class ScreenHost(private val activity: Activity, private val ui: ArcadeUi) {
    val view = FrameLayout(activity).apply {
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xFF1D1240.toInt(), ArcadeUi.BACKGROUND, ArcadeUi.BACKGROUND)
        )
    }

    /** Changes whenever a different screen is shown; used to drop late results. */
    var generation = 0
        private set

    private var current: View? = null
    private var currentKey = ""
    private var currentDepth = 0
    private var currentScroll: ScrollView? = null
    private var message: View? = null

    /**
     * A deeper screen slides in from the right, a shallower one from the left and
     * a sibling fades. Showing the same [key] again refreshes it in place and
     * keeps the scroll position.
     */
    fun show(
        key: String,
        depth: Int,
        screen: View,
        scroll: ScrollView? = null,
        body: LinearLayout? = null,
        animate: Boolean = true
    ) {
        val refresh = key == currentKey
        // The game view keeps redrawing, so it is removed at once rather than faded out.
        val leavingGame = currentKey == "GAME"
        val direction = Integer.signum(depth - currentDepth)
        val offsetY = if (refresh) currentScroll?.scrollY ?: 0 else 0
        val outgoing = current
        if (!refresh) generation++

        // Finish anything still in flight so screens never pile up.
        for (index in view.childCount - 1 downTo 0) {
            val child = view.getChildAt(index)
            if (child !== outgoing && child !== message) view.removeViewAt(index)
        }
        current = screen
        currentKey = key
        currentDepth = depth
        currentScroll = scroll
        screen.isClickable = true // Swallows touches meant for the screen underneath.
        view.addView(screen, FrameLayout.LayoutParams(-1, -1))
        message?.bringToFront()

        if (refresh || outgoing == null || !animate || leavingGame) {
            outgoing?.let(view::removeView)
            if (offsetY > 0) scroll?.post { scroll.scrollTo(0, offsetY) }
            return
        }

        val shift = ui.dp(48f) * direction.toFloat()
        outgoing.animate().cancel()
        outgoing.animate().alpha(0f).translationX(-shift).setDuration(140)
            .withEndAction { view.removeView(outgoing) }.start()
        screen.alpha = 0f
        screen.translationX = shift
        screen.animate().alpha(1f).translationX(0f).setDuration(240)
            .setInterpolator(DecelerateInterpolator(1.8f)).start()
        body?.post { stagger(body) }
    }

    /** Cards rise into place one after another. */
    private fun stagger(body: ViewGroup) {
        for (index in 0 until minOf(body.childCount, 8)) {
            val child = body.getChildAt(index)
            child.alpha = 0f
            child.translationY = ui.dp(18f).toFloat()
            child.animate().alpha(1f).translationY(0f)
                .setStartDelay(30L * index).setDuration(230)
                .setInterpolator(DecelerateInterpolator()).start()
        }
    }

    fun showMessage(text: String) {
        message?.let(view::removeView)
        val bubble: TextView = ui.text(text, 13f, ArcadeUi.WHITE, gravity = Gravity.CENTER).apply {
            background = ui.rounded(0xFF2D2650.toInt(), 16f, ArcadeUi.OUTLINE)
            setPadding(ui.dp(16f), ui.dp(12f), ui.dp(16f), ui.dp(12f))
            elevation = ui.dp(12f).toFloat()
        }
        message = bubble
        view.addView(bubble, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            setMargins(ui.dp(16f), 0, ui.dp(16f), ui.dp(28f))
        })
        bubble.alpha = 0f
        bubble.translationY = ui.dp(24f).toFloat()
        bubble.animate().alpha(1f).translationY(0f).setDuration(200).start()
        bubble.postDelayed({
            bubble.animate().alpha(0f).setDuration(200).withEndAction {
                view.removeView(bubble)
                if (message === bubble) message = null
            }.start()
        }, 3200L)
    }
}
