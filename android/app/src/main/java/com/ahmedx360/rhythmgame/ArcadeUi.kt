package com.ahmedx360.rhythmgame

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

data class ArcadePage(
    val root: LinearLayout,
    val body: LinearLayout,
    val scroll: ScrollView
)

enum class ButtonStyle { PRIMARY, SECONDARY, GHOST }

/** The app's design system: colors, type, controls and the two page layouts. */
class ArcadeUi(
    private val activity: Activity,
    private val profile: LocalGameData
) {
    companion object {
        val WHITE = 0xFFF5F3FF.toInt()
        val MUTED = 0xFFA7A1BF.toInt()
        val PURPLE = 0xFF9B6BFF.toInt()
        val PINK = 0xFFE356C8.toInt()
        val GOLD = 0xFFFFC857.toInt()
        val DANGER = 0xFFFF6B8A.toInt()
        val SURFACE = 0xF2161228.toInt()
        val SURFACE_HIGH = 0xFF221C3A.toInt()
        val OUTLINE = 0x26FFFFFF
        val BACKGROUND = 0xFF0B0816.toInt()

        private val MEDIUM: Typeface by lazy { Typeface.create("sans-serif-medium", Typeface.NORMAL) }
        private val REGULAR: Typeface by lazy { Typeface.create("sans-serif", Typeface.NORMAL) }
        private val DISPLAY: Typeface by lazy { Typeface.create("sans-serif-black", Typeface.ITALIC) }
    }

    fun dp(value: Float): Int =
        (value * activity.resources.displayMetrics.density + 0.5f).toInt()

    fun dpValue(value: Float): Int = dp(value)

    // ---- drawables ---------------------------------------------------------

    fun rounded(color: Int, radius: Float, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (stroke != null) setStroke(dp(1f), stroke)
        }

    fun gradient(radius: Float, vararg colors: Int): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
            cornerRadius = dp(radius).toFloat()
        }

    fun ripple(content: Drawable, radius: Float): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), content, rounded(-1, radius))

    /** Shrinks the view slightly while it is held down. */
    fun pressable(view: View) {
        view.setOnTouchListener { target, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    target.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    target.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
            }
            false
        }
    }

    // ---- type and controls -------------------------------------------------

    fun text(
        value: String,
        size: Float = 15f,
        color: Int = WHITE,
        bold: Boolean = false,
        italic: Boolean = false,
        gravity: Int = Gravity.START
    ): TextView = TextView(activity).apply {
        text = value
        textSize = when {
            size < 11.5f -> 12.5f
            size < 14f -> size + 1.5f
            else -> size
        }
        setTextColor(color)
        this.gravity = gravity or Gravity.CENTER_VERTICAL
        val base = if (bold) MEDIUM else REGULAR
        typeface = if (italic) Typeface.create(base, Typeface.ITALIC) else base
        setPadding(dp(2f), dp(2f), dp(2f), dp(2f))
    }

    fun button(
        label: String,
        action: () -> Unit,
        gold: Boolean = false,
        compact: Boolean = false,
        style: ButtonStyle = if (gold) ButtonStyle.PRIMARY else ButtonStyle.SECONDARY
    ): Button = Button(activity).apply {
        text = label
        isAllCaps = false
        textSize = if (compact) 13f else 15f
        setTextColor(if (style == ButtonStyle.GHOST) MUTED else WHITE)
        typeface = MEDIUM
        gravity = Gravity.CENTER
        stateListAnimator = null
        minHeight = dp(if (compact) 40f else 50f)
        minimumHeight = minHeight
        minWidth = dp(48f)
        minimumWidth = minWidth
        setPadding(dp(16f), 0, dp(16f), 0)
        val radius = if (compact) 20f else 25f
        background = ripple(
            when (style) {
                ButtonStyle.PRIMARY -> gradient(radius, 0xFF7C4DFF.toInt(), 0xFFC946C9.toInt())
                ButtonStyle.SECONDARY -> rounded(SURFACE_HIGH, radius, OUTLINE)
                ButtonStyle.GHOST -> rounded(0x00000000, radius)
            },
            radius
        )
        pressable(this)
        setOnClickListener { action() }
    }

    fun icon(resource: Int, tint: Int = WHITE, inset: Float = 10f): ImageView =
        ImageView(activity).apply {
            setImageResource(resource)
            imageTintList = ColorStateList.valueOf(tint)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(inset), dp(inset), dp(inset), dp(inset))
        }

    fun iconButton(
        resource: Int,
        description: String,
        tint: Int = WHITE,
        action: () -> Unit
    ): ImageView = icon(resource, tint).apply {
        contentDescription = description
        background = ripple(rounded(0x00000000, 24f), 24f)
        isClickable = true
        isFocusable = true
        setOnClickListener { action() }
    }

    fun avatar(size: Float): TextView =
        text(
            profile.playerName().take(1).uppercase(), size * 0.4f, WHITE, true,
            gravity = Gravity.CENTER
        ).apply {
            background = gradient(size / 2f, 0xFF7C4DFF.toInt(), 0xFFC946C9.toInt())
        }

    fun chip(value: String, iconResource: Int? = null, tint: Int = GOLD): LinearLayout =
        LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9f), dp(5f), dp(11f), dp(5f))
            background = rounded(SURFACE_HIGH, 16f, OUTLINE)
            if (iconResource != null) {
                addView(icon(iconResource, tint, 0f), LinearLayout.LayoutParams(dp(14f), dp(14f)).apply {
                    rightMargin = dp(5f)
                })
            }
            addView(text(value, 12f, WHITE, true))
        }

    fun progressBar(value: Int, maximum: Int): ProgressBar =
        ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            val track = rounded(0x22FFFFFF, 4f)
            val fill = ClipDrawable(
                gradient(4f, PURPLE, PINK), Gravity.START, ClipDrawable.HORIZONTAL
            )
            progressDrawable = LayerDrawable(arrayOf(track, fill)).apply {
                setId(0, android.R.id.background)
                setId(1, android.R.id.progress)
            }
            max = maximum.coerceAtLeast(1)
            progress = value.coerceIn(0, max)
        }

    fun slider(maximum: Int, value: Int, onChange: (Int) -> Unit): SeekBar =
        SeekBar(activity).apply {
            max = maximum
            progress = value.coerceIn(0, maximum)
            progressTintList = ColorStateList.valueOf(PURPLE)
            progressBackgroundTintList = ColorStateList.valueOf(0x55FFFFFF)
            thumb = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(WHITE)
                setSize(dp(20f), dp(20f))
                setStroke(dp(4f), PURPLE)
            }
            splitTrack = false
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    onChange(progress)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }

    fun toggle(initial: Boolean, description: String, changed: (Boolean) -> Unit): Switch =
        Switch(activity).apply {
            contentDescription = description
            showText = false
            fun track(color: Int) = rounded(color, 14f).apply { setSize(dp(50f), dp(28f)) }
            trackDrawable = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_checked), track(PURPLE))
                addState(intArrayOf(), track(0xFF3A3552.toInt()))
            }
            thumbDrawable = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(WHITE)
                setSize(dp(28f), dp(28f))
                setStroke(dp(3f), 0x00000000)
            }
            isChecked = initial
            setOnCheckedChangeListener { _, value -> changed(value) }
        }

    fun input(hintText: String, value: String = "", type: Int = InputType.TYPE_CLASS_TEXT): EditText =
        EditText(activity).apply {
            hint = hintText
            inputType = type
            setText(value)
            setSingleLine(true)
            textSize = 16f
            setTextColor(WHITE)
            setHintTextColor(MUTED)
            background = rounded(0xFF0F0C1D.toInt(), 14f, OUTLINE)
            setPadding(dp(14f), dp(13f), dp(14f), dp(13f))
        }

    // ---- containers --------------------------------------------------------

    fun card(
        parent: LinearLayout,
        padding: Int = 14,
        translucent: Boolean = false
    ): LinearLayout {
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(padding.coerceAtLeast(12).toFloat())
            setPadding(pad, pad, pad, pad)
            background = rounded(if (translucent) SURFACE else SURFACE_HIGH, 20f, OUTLINE)
            parent.addView(this, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(4f), dp(5f), dp(4f), dp(5f)) })
        }
    }

    /** Makes an existing card behave like a button. */
    fun clickableCard(card: LinearLayout, action: () -> Unit) {
        card.background = ripple(card.background, 20f)
        card.isClickable = true
        card.isFocusable = true
        pressable(card)
        card.setOnClickListener { action() }
    }

    fun row(vararg children: View): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        children.forEach { addView(it) }
    }

    fun column(): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
    }

    fun weighted(weight: Float = 1f, margin: Float = 0f): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight).apply {
            setMargins(dp(margin), 0, dp(margin), 0)
        }

    fun block(top: Float = 0f, bottom: Float = 0f): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(top), 0, dp(bottom)) }

    fun addEmptyState(parent: LinearLayout, iconResource: Int, title: String, message: String) {
        val card = card(parent, 24, true)
        card.gravity = Gravity.CENTER_HORIZONTAL
        card.addView(icon(iconResource, PURPLE, 0f), LinearLayout.LayoutParams(dp(40f), dp(40f)))
        card.addView(text(title, 16f, WHITE, true, gravity = Gravity.CENTER), block(top = 10f))
        card.addView(text(message, 13f, MUTED, gravity = Gravity.CENTER), block(top = 4f))
    }

    fun addSectionTitle(parent: LinearLayout, value: String) {
        parent.addView(text(value.uppercase(), 11f, MUTED, true).apply {
            letterSpacing = 0.08f
            setPadding(dp(10f), dp(14f), dp(4f), dp(4f))
        })
    }

    /** A segmented control. [onSelect] is only called when the choice changes. */
    fun addTabs(
        parent: LinearLayout,
        labels: List<String>,
        selected: Int,
        onSelect: (Int) -> Unit
    ) {
        var current = selected
        val cells = mutableListOf<TextView>()
        fun style() = cells.forEachIndexed { index, cell ->
            val active = index == current
            cell.setTextColor(if (active) WHITE else MUTED)
            cell.background = if (active) {
                gradient(18f, 0xFF7C4DFF.toInt(), 0xFFB04AD8.toInt())
            } else ripple(rounded(0x00000000, 18f), 18f)
            cell.isSelected = active
        }
        val tabs = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
            background = rounded(SURFACE, 22f, OUTLINE)
        }
        labels.forEachIndexed { index, label ->
            val cell = text(label, 12f, MUTED, true, gravity = Gravity.CENTER).apply {
                maxLines = 1
                setOnClickListener {
                    if (current != index) {
                        current = index
                        style()
                        onSelect(index)
                    }
                }
            }
            cells += cell
            tabs.addView(cell, LinearLayout.LayoutParams(0, dp(36f), 1f))
        }
        style()
        parent.addView(tabs, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(dp(4f), dp(4f), dp(4f), dp(8f)) })
    }

    // ---- pages -------------------------------------------------------------

    fun newPage(
        title: String,
        back: () -> Unit,
        shortcuts: Boolean,
        onProfile: () -> Unit,
        onAchievements: () -> Unit,
        onShop: () -> Unit
    ): ArcadePage {
        val root = column()
        val top = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f), dp(8f), dp(8f), dp(6f))
        }
        val size = LinearLayout.LayoutParams(dp(42f), dp(42f))
        top.addView(iconButton(R.drawable.ic_back, "Back", action = back), size)
        top.addView(text(title, 19f, WHITE, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(6f), 0, dp(4f), 0)
        }, weighted())
        top.addView(chip(profile.gems().toString(), R.drawable.ic_gem))
        if (shortcuts) {
            top.addView(avatar(32f).apply {
                contentDescription = "Profile, level ${profile.level()}"
                setOnClickListener { onProfile() }
            }, LinearLayout.LayoutParams(dp(32f), dp(32f)).apply { setMargins(dp(8f), 0, 0, 0) })
            top.addView(iconButton(R.drawable.ic_trophy, "Achievements", action = onAchievements),
                LinearLayout.LayoutParams(dp(40f), dp(40f)))
            top.addView(iconButton(R.drawable.ic_bag, "Shop", action = onShop),
                LinearLayout.LayoutParams(dp(40f), dp(40f)))
        }
        root.addView(top, block())

        val scroll = ScrollView(activity).apply {
            isFillViewport = true
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            setPadding(dp(10f), 0, dp(10f), dp(20f))
        }
        val body = column()
        scroll.addView(body, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return ArcadePage(root, body, scroll)
    }

    fun mainMenu(
        onPlay: () -> Unit,
        onProfile: () -> Unit,
        onOptions: () -> Unit,
        onShop: () -> Unit,
        onChallenge: () -> Unit,
        onLeaderboard: () -> Unit,
        onAchievements: () -> Unit,
        onMessages: () -> Unit,
        onMultiplayer: () -> Unit
    ): View {
        val content = column().apply { setPadding(dp(16f), dp(12f), dp(16f), dp(16f)) }

        val profileCard = card(content, 12, true)
        profileCard.orientation = LinearLayout.HORIZONTAL
        profileCard.gravity = Gravity.CENTER_VERTICAL
        profileCard.addView(avatar(46f), LinearLayout.LayoutParams(dp(46f), dp(46f)))
        val details = column().apply { setPadding(dp(12f), 0, dp(8f), 0) }
        details.addView(text(profile.playerName(), 15f, WHITE, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        details.addView(text("Level ${profile.level()}  ·  ${profile.xp()} XP", 11f, MUTED))
        details.addView(progressBar(profile.levelProgress(), 1000), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(5f)
        ).apply { topMargin = dp(4f) })
        profileCard.addView(details, weighted())
        profileCard.addView(chip(profile.gems().toString(), R.drawable.ic_gem))
        profileCard.addView(iconButton(R.drawable.ic_settings, "Options", action = onOptions),
            LinearLayout.LayoutParams(dp(44f), dp(44f)))
        clickableCard(profileCard, onProfile)

        content.addView(View(activity), LinearLayout.LayoutParams(1, 0, 1f))
        content.addView(text("TAPTAP", 22f, WHITE, true, gravity = Gravity.CENTER).apply {
            typeface = DISPLAY
            letterSpacing = 0.3f
        }, block(top = 20f))
        content.addView(text("REBORN 2", 42f, WHITE, true, gravity = Gravity.CENTER).apply {
            typeface = DISPLAY
            maxLines = 1
            setShadowLayer(dp(14f).toFloat(), 0f, 0f, 0xCC9B4DFF.toInt())
        }, block())
        content.addView(
            text("Developed with YouTube", 11f, MUTED, gravity = Gravity.CENTER), block()
        )

        val play = FrameLayout(activity).apply {
            background = ripple(
                gradient(60f, 0xFF7C4DFF.toInt(), 0xFFE356C8.toInt()), 60f
            )
            elevation = dp(10f).toFloat()
            contentDescription = "Play"
            isClickable = true
            isFocusable = true
            setOnClickListener { onPlay() }
        }
        play.addView(icon(R.drawable.ic_play, WHITE, 0f),
            FrameLayout.LayoutParams(dp(52f), dp(52f), Gravity.CENTER))
        val halo = View(activity).apply {
            background = rounded(0x00000000, 70f, 0xAAB57CFF.toInt())
        }
        val playArea = FrameLayout(activity).apply {
            clipChildren = false
            addView(halo, FrameLayout.LayoutParams(dp(120f), dp(120f), Gravity.CENTER))
            addView(play, FrameLayout.LayoutParams(dp(120f), dp(120f), Gravity.CENTER))
        }
        content.addView(playArea, block(top = 14f, bottom = 14f).apply { height = dp(156f) })
        pulse(halo)
        content.addView(View(activity), LinearLayout.LayoutParams(1, 0, 1f))

        fun tile(label: String, iconResource: Int, action: () -> Unit): LinearLayout =
            column().apply {
                setPadding(dp(14f), dp(14f), dp(14f), dp(14f))
                background = rounded(SURFACE, 20f, OUTLINE)
                addView(icon(iconResource, 0xFFC4A5FF.toInt(), 0f),
                    LinearLayout.LayoutParams(dp(26f), dp(26f)))
                addView(text(label, 14f, WHITE, true), block(top = 8f))
                clickableCard(this, action)
            }
        fun pair(first: View, second: View) {
            content.addView(row().apply {
                addView(first, weighted(margin = 5f))
                addView(second, weighted(margin = 5f))
            }, block(top = 10f))
        }
        pair(tile("Shop", R.drawable.ic_bag, onShop),
            tile("Challenge", R.drawable.ic_flag, onChallenge))
        pair(tile("Multiplayer", R.drawable.ic_people, onMultiplayer),
            tile("Leaderboard", R.drawable.ic_ranking, onLeaderboard))

        content.addView(row(
            button("Messages", onMessages, style = ButtonStyle.GHOST, compact = true),
            button("Achievements", onAchievements, style = ButtonStyle.GHOST, compact = true)
        ).apply { gravity = Gravity.CENTER }, block(top = 10f))

        val scroll = ScrollView(activity).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(content)
        }
        return FrameLayout(activity).apply {
            addView(ImageView(activity).apply {
                setImageResource(R.drawable.home_background)
                scaleType = ImageView.ScaleType.CENTER_CROP
                alpha = 0.45f
            }, FrameLayout.LayoutParams(-1, -1))
            addView(scroll, FrameLayout.LayoutParams(-1, -1))
        }
    }

    /** Expanding ring behind the play button; runs only while it is on screen. */
    private fun pulse(view: View) {
        val animator = ObjectAnimator.ofPropertyValuesHolder(
            view,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.3f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.3f),
            PropertyValuesHolder.ofFloat(View.ALPHA, 0.9f, 0f)
        ).apply {
            duration = 1600
            repeatCount = ValueAnimator.INFINITE
            interpolator = DecelerateInterpolator()
        }
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = animator.start()
            override fun onViewDetachedFromWindow(v: View) = animator.cancel()
        })
    }
}
