package com.ahmedx360.rhythmgame

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Button

data class ArcadePage(
    val root: LinearLayout,
    val body: LinearLayout
)

class ArcadeUi(
    private val activity: Activity,
    private val profile: LocalGameData
) {
    companion object {
        val WHITE = 0xFFF6F4FA.toInt()
        val MUTED = 0xFFB9B6C3.toInt()
        val PURPLE = 0xFFCE55FF.toInt()
        val GOLD = 0xFFFFC52B.toInt()
        val PANEL = 0xE517171D.toInt()
        val PANEL_LIGHT = 0xDB25242C.toInt()
        val BLACK = 0xFF07070B.toInt()
    }

    private fun dp(value: Float): Int =
        (value * activity.resources.displayMetrics.density + 0.5f).toInt()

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
            size < 9.5f -> 12f
            size < 11.5f -> 13.5f
            size < 14f -> size + 2f
            size < 18f -> size + 1.5f
            else -> size * 1.08f
        }
        setTextColor(color)
        this.gravity = gravity or Gravity.CENTER_VERTICAL
        typeface = Typeface.create(
            "sans-serif-condensed",
            when {
                bold && italic -> Typeface.BOLD_ITALIC
                bold -> Typeface.BOLD
                italic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
        )
        includeFontPadding = true
        setPadding(dp(2f), dp(3f), dp(2f), dp(3f))
    }

    fun button(
        label: String,
        action: () -> Unit,
        gold: Boolean = false,
        compact: Boolean = false
    ): Button = Button(activity).apply {
        text = label
        isAllCaps = false
        textSize = if (compact) 13f else 16f
        setTextColor(if (gold) GOLD else WHITE)
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        gravity = Gravity.CENTER
        minHeight = dp(if (compact) 41f else 49f)
        setPadding(dp(9f), dp(3f), dp(9f), dp(3f))
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            if (gold) intArrayOf(0xFF29221B.toInt(), 0xFF100F12.toInt())
            else intArrayOf(0xFF242129.toInt(), 0xFF111116.toInt())
        ).apply {
            cornerRadius = dp(5f).toFloat()
            setStroke(dp(if (gold) 2f else 1f), if (gold) GOLD else PURPLE)
        }
        setOnClickListener { action() }
    }

    fun card(
        parent: LinearLayout,
        padding: Int = 12,
        translucent: Boolean = false
    ): LinearLayout {
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(padding.toFloat()), dp(padding.toFloat()), dp(padding.toFloat()), dp(padding.toFloat()))
            background = GradientDrawable().apply {
                setColor(if (translucent) 0xC817171D.toInt() else PANEL)
                cornerRadius = dp(8f).toFloat()
                setStroke(dp(1f), 0x553A3945)
            }
            parent.addView(this, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dp(6f), dp(5f), dp(6f), dp(5f))
            })
        }
    }

    fun newPage(
        title: String,
        back: () -> Unit,
        onProfile: () -> Unit,
        onAchievements: () -> Unit,
        onShop: () -> Unit,
        onMessages: () -> Unit
    ): ArcadePage {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = activity.resources.displayMetrics.heightPixels
            background = BitmapDrawable(
                activity.resources,
                android.graphics.BitmapFactory.decodeResource(
                    activity.resources,
                    R.drawable.club_background
                )
            ).apply { gravity = Gravity.FILL }
        }

        val top = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
            background = GradientDrawable().apply {
                setColor(0xF20A0A0D.toInt())
                cornerRadius = dp(7f).toFloat()
                setStroke(dp(1f), 0xFF37353D.toInt())
            }
        }
        val topParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(48f)
        ).apply { setMargins(dp(10f), dp(7f), dp(10f), 0) }
        root.addView(top, topParams)

        val backButton = text("‹", 27f, WHITE, true, gravity = Gravity.CENTER).apply {
            setOnClickListener { back() }
        }
        top.addView(backButton, LinearLayout.LayoutParams(dp(26f), ViewGroup.LayoutParams.MATCH_PARENT))

        val levelColumn = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(3f), 0, dp(4f), 0)
            setOnClickListener { onProfile() }
        }
        val levelLine = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(text("Level ${profile.level()}", 10f, WHITE, true), LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ))
        }
        levelColumn.addView(levelLine)
        val progress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = profile.levelProgress()
            progressTintList = android.content.res.ColorStateList.valueOf(PURPLE)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0xFF09090B.toInt())
        }
        levelColumn.addView(progress, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(3f)
        ))
        top.addView(levelColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.25f))

        top.addView(text("♦ ${profile.gems()}", 12f, WHITE, true, gravity = Gravity.CENTER).apply {
            setPadding(dp(3f), 0, dp(3f), 0)
        }, LinearLayout.LayoutParams(dp(53f), ViewGroup.LayoutParams.MATCH_PARENT))

        fun icon(label: String, click: () -> Unit) {
            top.addView(text(label, 19f, WHITE, true, gravity = Gravity.CENTER).apply {
                setOnClickListener { click() }
            }, LinearLayout.LayoutParams(dp(36f), ViewGroup.LayoutParams.MATCH_PARENT))
        }
        icon("✉") { onMessages() }
        icon("♙") { onAchievements() }
        icon("🛒") { onShop() }

        val titleBar = FrameLayout(activity).apply {
            setBackgroundColor(0xFF09090B.toInt())
        }
        val titleText = text(title, 19f, WHITE, true, gravity = Gravity.CENTER).apply {
            letterSpacing = 0.04f
        }
        titleBar.addView(titleText, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        root.addView(titleBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(47f)
        ).apply { setMargins(0, dp(3f), 0, 0) })

        val scroll = ScrollView(activity).apply {
            isFillViewport = true
            clipToPadding = false
            setPadding(dp(9f), dp(7f), dp(9f), dp(12f))
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(6f))
        }
        scroll.addView(body, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        return ArcadePage(root, body)
    }

    fun addTabs(
        parent: LinearLayout,
        labels: List<String>,
        selected: Int,
        onSelect: (Int) -> Unit
    ) {
        val tabs = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xEE09090C.toInt())
        }
        labels.forEachIndexed { index, label ->
            val cell = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            cell.addView(text(
                label,
                12f,
                if (index == selected) WHITE else MUTED,
                true,
                gravity = Gravity.CENTER
            ), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42f)
            ))
            val underline = View(activity).apply {
                setBackgroundColor(if (index == selected) PURPLE else Color.TRANSPARENT)
            }
            cell.addView(underline, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3f)
            ))
            cell.setOnClickListener { onSelect(index) }
            tabs.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        parent.addView(tabs, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(45f)
        ))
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
        val frame = FrameLayout(activity)
        val background = ImageView(activity).apply {
            setImageResource(R.drawable.home_background)
            scaleType = ImageView.ScaleType.CENTER_CROP
            colorFilter = android.graphics.PorterDuffColorFilter(
                0x4020062E.toInt(),
                android.graphics.PorterDuff.Mode.SRC_ATOP
            )
        }
        frame.addView(background, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        // Wide, taller profile strip: the two detail lines now have enough
        // vertical room and the text gets nearly the full screen width.
        val profileBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackground(GradientDrawable().apply {
                setColor(0xCC09090D.toInt())
                cornerRadius = dp(8f).toFloat()
                setStroke(dp(1f), 0x663D3946)
            })
            setPadding(dp(8f), dp(5f), dp(8f), dp(5f))
            setOnClickListener { onProfile() }
        }
        val avatar = text("●", 31f, 0xFFCED7EA.toInt(), true, gravity = Gravity.CENTER).apply {
            setBackground(GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF151C2A.toInt())
                setStroke(dp(1f), 0xFFBBB5C7.toInt())
            })
        }
        profileBar.addView(avatar, LinearLayout.LayoutParams(dp(46f), dp(46f)))

        val profileDetails = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val name = text(profile.playerName(), 13f, WHITE, true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val level = text("Level ${profile.level()}  ·  ${profile.xp()} XP", 10f, MUTED).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        profileDetails.addView(name, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(25f)
        ))
        profileDetails.addView(level, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(25f)
        ))
        profileBar.addView(profileDetails, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.MATCH_PARENT, 1f
        ).apply { leftMargin = dp(8f) })
        profileBar.addView(text("⚙", 25f, WHITE, true, gravity = Gravity.CENTER).apply {
            setOnClickListener { onOptions() }
        }, LinearLayout.LayoutParams(dp(48f), dp(48f)))

        frame.addView(profileBar, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(70f), Gravity.TOP
        ).apply {
            setMargins(dp(4f), dp(5f), dp(4f), 0)
        })

        // Keep the whole menu stack together and center it in the space below
        // the profile bar instead of pinning the play/menu controls near the top.
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
        }
        frame.addView(content, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ).apply {
            topMargin = dp(78f)
            leftMargin = dp(4f)
            rightMargin = dp(4f)
        })

        val logoBlock = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, dp(8f), 0, dp(2f))
        }
        logoBlock.addView(text("TAPTAP", 24f, WHITE, true, true, Gravity.CENTER))
        logoBlock.addView(text("REBORN 2", 38f, 0xFFD05CFF.toInt(), true, true, Gravity.CENTER).apply {
            setShadowLayer(dp(8f).toFloat(), 0f, 0f, 0xFF9E2AE0.toInt())
            letterSpacing = -0.02f
        })
        logoBlock.addView(text("Developed with YouTube", 8f, MUTED, false, false, Gravity.CENTER))
        content.addView(logoBlock, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(105f)
        ))

        val playButton = FrameLayout(activity).apply {
            setBackground(GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x33130824)
                setStroke(dp(3f), 0xFFD54EFF.toInt())
            })
            elevation = dp(8f).toFloat()
        }
        playButton.addView(text("▶", 49f, 0xFFF0C7FF.toInt(), true, gravity = Gravity.CENTER).apply {
            setShadowLayer(dp(12f).toFloat(), 0f, 0f, 0xFFD84EFF.toInt())
        }, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        playButton.setOnClickListener { onPlay() }
        content.addView(playButton, LinearLayout.LayoutParams(dp(132f), dp(132f)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(10f)
            bottomMargin = dp(12f)
        })

        fun menu(label: String, action: () -> Unit) {
            val item = text(label, 22f, 0xFFF2E9FF.toInt(), true, true, Gravity.CENTER).apply {
                letterSpacing = 0.02f
                setShadowLayer(dp(3f).toFloat(), 0f, dp(2f).toFloat(), 0xFF6E53A0.toInt())
                setOnClickListener { action() }
            }
            content.addView(item, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44f)
            ))
        }
        menu("SHOP") { onShop() }
        menu("CHALLENGE") { onChallenge() }
        menu("MULTIPLAYER") { onMultiplayer() }
        menu("LEADERBOARD") { onLeaderboard() }

        // Keep the two shortcuts as a compact group at the horizontal center.
        val bottom = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        bottom.addView(text("✉", 21f, WHITE, true, gravity = Gravity.CENTER).apply {
            setOnClickListener { onMessages() }
        }, LinearLayout.LayoutParams(dp(58f), dp(42f)).apply {
            setMargins(dp(8f), 0, dp(8f), 0)
        })
        bottom.addView(text("🏅", 21f, WHITE, true, gravity = Gravity.CENTER).apply {
            setOnClickListener { onAchievements() }
        }, LinearLayout.LayoutParams(dp(58f), dp(42f)).apply {
            setMargins(dp(8f), 0, dp(8f), 0)
        })
        content.addView(bottom, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(46f)
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(8f)
        })
        return frame
    }

    fun addSectionTitle(parent: LinearLayout, value: String) {
        parent.addView(text(value.uppercase(), 11f, WHITE, true).apply {
            letterSpacing = 0.03f
            setPadding(dp(6f), dp(9f), dp(4f), dp(3f))
        })
    }

    fun dpValue(value: Float): Int = dp(value)
}
