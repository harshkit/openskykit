package com.mobilerun.portal.agent

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.mobilerun.portal.R
import com.mobilerun.portal.service.MobilerunAccessibilityService
import com.mobilerun.portal.agent.AgentOverlay.INK
import com.mobilerun.portal.agent.AgentOverlay.TEXT
import com.mobilerun.portal.agent.AgentOverlay.TEXT2
import com.mobilerun.portal.agent.AgentOverlay.MUTED
import com.mobilerun.portal.agent.AgentOverlay.SKY
import com.mobilerun.portal.agent.AgentOverlay.GREEN
import com.mobilerun.portal.agent.AgentOverlay.AMBER
import com.mobilerun.portal.agent.AgentOverlay.RED

/**
 * OpenskyKit: Home (talk or type), with Activity and Settings one level deeper.
 * Talking is the common path, so it is the only big thing on the first screen.
 */
class AgentActivity : Activity() {
    companion object {
        const val REPO = "https://github.com/harshkit/openskykit"
        const val KEYS = "https://openrouter.ai/keys"
        const val LICENCE = "https://www.gnu.org/licenses/agpl-3.0.html"
    }

    private enum class Screen { SETUP, HOME, ACTIVITY, SETTINGS }
    private var screen = Screen.HOME
    private lateinit var root: FrameLayout
    private var dp = 1f
    private var task: EditText? = null
    private var onLogLine: (() -> Unit)? = null
    private var pendingTask: String? = null
    private val speechReq = 42
    private val micReq = 43
    private val p by lazy { AgentRunner.prefs(this) }

    // ---- building blocks --------------------------------------------------------------------

    private fun px(v: Int) = (v * dp).toInt()
    private fun font(medium: Boolean) = Typeface.create(if (medium) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)

    private fun text(s: CharSequence, size: Float, color: Int, medium: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); typeface = font(medium)
    }

    private fun surface(radius: Float, fill: Int = Color.argb(14, 255, 255, 255)) = GradientDrawable().apply {
        cornerRadius = radius; setColor(fill); setStroke(px(1), Color.argb(20, 255, 255, 255))
    }

    /** Ripple on press, so every tap answers instantly (feedback on touch-down). */
    private fun pressable(v: View, bg: android.graphics.drawable.Drawable) {
        v.background = RippleDrawable(ColorStateList.valueOf(Color.argb(36, 255, 255, 255)), bg, null)
        v.isClickable = true
    }

    private fun icon(res: Int, tint: Int, size: Int = 20) = ImageView(this).apply {
        setImageResource(res); imageTintList = ColorStateList.valueOf(tint)
        layoutParams = LinearLayout.LayoutParams(px(size), px(size))
    }

    private fun gap(h: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, px(h)) }

    private fun col(vararg kids: View) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; kids.forEach { addView(it) } }

    private fun card(vararg kids: View) = col(*kids).apply {
        setPadding(px(20), px(16), px(20), px(16)); background = surface(26 * dp)
    }

    /** Grouped list section, Settings-app style: a quiet label above a card of rows. */
    private fun section(label: String, vararg rows: View) = col(
        text(label, 13f, TEXT2, true).apply { setPadding(px(20), 0, 0, px(8)) },
        col(*rows).apply { setPadding(px(16), px(4), px(16), px(4)); background = surface(22 * dp) },
        gap(24),
    )

    private fun row(label: String, right: View? = null, chevron: Boolean = false, onTap: (() -> Unit)? = null) =
        LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = px(52)
            addView(text(label, 16f, TEXT), LinearLayout.LayoutParams(0, -2, 1f))
            right?.let { addView(it) }
            if (chevron) addView(icon(R.drawable.ic_osk_chevron_right, MUTED, 16).apply {
                (layoutParams as LinearLayout.LayoutParams).marginStart = px(6)
            })
            onTap?.let { f -> pressable(this, GradientDrawable()); setOnClickListener { f() } }
        }

    private fun value(s: String, color: Int = TEXT2) = text(s, 15f, color)

    private fun field(hint: String, value: String, secret: Boolean = false) = EditText(this).apply {
        this.hint = hint; setText(value); textSize = 14f; typeface = Typeface.MONOSPACE; isSingleLine = true
        setTextColor(TEXT); setHintTextColor(MUTED)
        if (secret) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        setPadding(px(14), px(12), px(14), px(12))
        background = surface(16 * dp, Color.argb(10, 255, 255, 255))
    }

    private fun button(label: String, primary: Boolean, onTap: () -> Unit) = text(label, 16f, if (primary) INK else TEXT, true).apply {
        gravity = Gravity.CENTER
        pressable(this, GradientDrawable().apply { cornerRadius = 16 * dp; setColor(if (primary) TEXT else Color.argb(18, 255, 255, 255)) })
        setOnClickListener { onTap() }
    }

    private fun toggle(key: String, def: Boolean) = Switch(this).apply {
        isChecked = p.getBoolean(key, def)
        val st = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        thumbTintList = ColorStateList(st, intArrayOf(TEXT, TEXT2))
        trackTintList = ColorStateList(st, intArrayOf(SKY, Color.argb(60, 255, 255, 255)))
        setOnCheckedChangeListener { _, on -> p.edit().putBoolean(key, on).apply() }
    }

    private fun dot(color: Int) = View(this).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        layoutParams = LinearLayout.LayoutParams(px(8), px(8)).apply { marginEnd = px(8) }
    }

    private fun open(url: String) = runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private val a11yOn get() = MobilerunAccessibilityService.getInstance() != null
    private val version by lazy { runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?" }

    /** Top bar for inner screens: back, title, optional action. Same place on every screen. */
    private fun bar(title: String, action: View? = null) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(ImageButton(this@AgentActivity).apply {
            setImageResource(R.drawable.ic_osk_chevron_left); imageTintList = ColorStateList.valueOf(TEXT)
            pressable(this, GradientDrawable().apply { shape = GradientDrawable.OVAL })
            contentDescription = "Back"; setOnClickListener { show(Screen.HOME) }
        }, LinearLayout.LayoutParams(px(44), px(44)))
        addView(text(title, 20f, TEXT, true).apply { setPadding(px(4), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        action?.let { addView(it) }
        layoutParams = LinearLayout.LayoutParams(-1, px(56))
    }

    private fun page(vararg kids: View) = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        addView(col(*kids).apply { setPadding(px(16), px(8), px(16), px(40)) })
    }

    // ---- screens ----------------------------------------------------------------------------

    private fun show(s: Screen) {
        screen = s
        onLogLine = null
        val v = when (s) { Screen.SETUP -> setup(); Screen.HOME -> home(); Screen.ACTIVITY -> activityScreen(); Screen.SETTINGS -> settings() }
        root.removeAllViews(); root.addView(v)
        v.alpha = 0f; v.animate().alpha(1f).setDuration(160).start()   // calm cross-fade between screens
    }

    private fun home(): View {
        val ready = a11yOn
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(text("OpenskyKit", 20f, TEXT, true).apply { setPadding(px(4), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(dot(if (ready) GREEN else AMBER))
            addView(text(if (ready) "Ready" else "Needs access", 14f, TEXT2).apply {
                if (!ready) setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            })
            addView(ImageButton(this@AgentActivity).apply {
                setImageResource(R.drawable.ic_osk_sliders); imageTintList = ColorStateList.valueOf(TEXT2)
                pressable(this, GradientDrawable().apply { shape = GradientDrawable.OVAL })
                contentDescription = "Settings"; setOnClickListener { show(Screen.SETTINGS) }
            }, LinearLayout.LayoutParams(px(44), px(44)).apply { marginStart = px(8) })
            layoutParams = LinearLayout.LayoutParams(-1, px(56))
        }

        val ms = 3.4f
        val mascot = LinearLayout(this).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(alive(AgentOverlay.CursorView(this@AgentActivity, ms)), LinearLayout.LayoutParams((88 * ms).toInt(), (124 * ms).toInt()))
        }
        val talk = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            pressable(this, GradientDrawable().apply { cornerRadius = 22 * dp; setColor(TEXT) })
            addView(icon(R.drawable.ic_osk_mic, INK))
            addView(text("Start talking", 17f, INK, true).apply { setPadding(px(10), 0, 0, 0) })
            setOnClickListener { runTask("") }
            layoutParams = LinearLayout.LayoutParams(-1, px(56))
            squish(this)
        }
        val t = field("Or type a task", task?.text?.toString().orEmpty()).apply {
            typeface = font(false); textSize = 15f; isSingleLine = false; maxLines = 4
        }
        task = t
        val send = ImageButton(this).apply {
            setImageResource(R.drawable.ic_osk_arrow_up); imageTintList = ColorStateList.valueOf(INK)
            pressable(this, GradientDrawable().apply { cornerRadius = 16 * dp; setColor(SKY) })
            contentDescription = "Run task"; setOnClickListener { runTask(t.text.toString()) }
        }
        val typeRow = LinearLayout(this).apply {
            gravity = Gravity.BOTTOM
            addView(t, LinearLayout.LayoutParams(0, -2, 1f))
            addView(send, LinearLayout.LayoutParams(px(48), px(48)).apply { marginStart = px(8) })
        }
        val tries = listOf("Open WhatsApp", "What's my battery level?", "Turn on Wi-Fi", "Open my last photo")
        val chips = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(LinearLayout(this@AgentActivity).apply {
                tries.forEachIndexed { i, s ->
                    addView(text(s, 14f, TEXT2).apply {
                        gravity = Gravity.CENTER; setPadding(px(14), 0, px(14), 0)
                        pressable(this, GradientDrawable().apply { cornerRadius = 18 * dp; setColor(Color.TRANSPARENT); setStroke(px(1), Color.argb(30, 255, 255, 255)) })
                        setOnClickListener { runTask(s) }
                    }, LinearLayout.LayoutParams(-2, px(36)).apply { if (i > 0) marginStart = px(8) })
                }
            })
        }
        val hero = card(
            gap(8), mascot, gap(12),
            text("Tell your phone what to do", 26f, TEXT, true).apply { letterSpacing = -0.01f; setLineSpacing(0f, 1.05f) },
            gap(8),
            text("It taps for you, talks back, and asks before it sends anything", 15f, TEXT2).apply { setLineSpacing(0f, 1.3f) },
            gap(24), talk, gap(12), typeRow, gap(16),
            text("Try saying", 13f, MUTED), gap(8), chips, gap(4),
        )

        // Recent: a glance only; the full log lives on its own screen.
        val recentBox = col()
        fun fillRecent() {
            recentBox.removeAllViews()
            val recent = history().takeLast(4)
            if (recent.isEmpty()) recentBox.addView(text("Nothing yet. Tap Start talking and say what you need", 14f, MUTED).apply { setLineSpacing(0f, 1.3f) })
            else recent.forEach { recentBox.addView(logLine(it, compact = true)) }
        }
        fillRecent()
        val seeAll = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(text("See all", 14f, TEXT2))
            addView(icon(R.drawable.ic_osk_chevron_right, TEXT2, 16))
        }
        val recentCard = card(
            LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; minimumHeight = px(32)
                addView(text("Recent activity", 14f, TEXT, true), LinearLayout.LayoutParams(0, -2, 1f)); addView(seeAll)
            },
            gap(8), recentBox,
        ).apply { pressable(this, surface(26 * dp)); setOnClickListener { show(Screen.ACTIVITY) } }

        val live = card().apply { visibility = View.GONE }
        fun fillLive() {
            live.removeAllViews()
            if (!AgentRunner.running) { live.visibility = View.GONE; return }
            live.visibility = View.VISIBLE
            val last = history().lastOrNull { !it.startsWith("──") }.orEmpty().removePrefix("Heard: ").trim('"')
            live.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(dot(SKY))
                addView(col(text("Working", 15f, TEXT, true), text(last.ifBlank { "Listening" }, 13f, TEXT2).apply {
                    maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                }), LinearLayout.LayoutParams(0, -2, 1f))
                addView(text("Stop", 15f, RED, true).apply { setPadding(px(12), px(8), 0, px(8)); setOnClickListener { AgentRunner.stop() } })
            })
        }
        fillLive()
        val footer = text("Version $version · © HarshKit · AGPL-3.0", 12f, MUTED).apply {
            gravity = Gravity.CENTER; setPadding(0, px(24), 0, 0)
        }
        onLogLine = { fillRecent(); fillLive() }
        live.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(16) }
        return page(header, gap(8), live, hero, gap(16), recentCard, footer)
    }

    private val micOn get() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private val modelOn get() = AgentRunner.check(AgentRunner.provider(p)) == null
    private fun needsSetup() = !a11yOn || !micOn || !modelOn

    /** One numbered step: what to do, why, and the one button that does it. Ticks itself when done. */
    private fun step(n: Int, title: String, body: String, done: Boolean, vararg actions: View) = card(
        LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(text(if (done) "✓" else "$n", 14f, if (done) INK else TEXT, true).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (done) GREEN else Color.argb(28, 255, 255, 255)) }
            }, LinearLayout.LayoutParams(px(28), px(28)).apply { marginEnd = px(12) })
            addView(text(title, 17f, TEXT, true), LinearLayout.LayoutParams(0, -2, 1f))
            if (done) addView(text("Done", 14f, GREEN))
        },
    ).apply {
        if (!done) {
            addView(text(body, 14f, TEXT2).apply { setLineSpacing(0f, 1.35f); setPadding(px(40), px(8), 0, px(4)) })
            actions.forEach { addView(it.apply {
                layoutParams = LinearLayout.LayoutParams(-1, if (it is EditText) -2 else px(44)).apply { topMargin = px(12); marginStart = px(40) }
            }) }
        }
    }

    private fun setup(): View {
        val a = a11yOn; val m = micOn; val k = modelOn
        val s1 = step(1, "Let it use your screen",
            "So it can tap and type for you. In the list, open Installed apps, pick OpenskyKit and turn it on. " +
            "If it is greyed out, open App info, tap the ⋮ menu, choose Allow restricted settings, then try again.", a,
            button("Open Accessibility settings", true) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            button("Open App info", false) { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) })
        val s2 = step(2, "Allow the microphone", "So you can just talk to it. It only listens while a task is running.", m,
            button("Allow microphone", true) { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), micReq) })

        val keyField = field("Paste your key, it starts with sk-or-", "", secret = true)
        val status = text("", 13f, TEXT2).apply { visibility = View.GONE }
        val s3 = step(3, "Connect a free AI model",
            "Tap Get a free key, sign in to OpenRouter, create a key and copy it. Come back and paste it below. " +
            "It only uses free models, so it never costs money.", k,
            button("Get a free key", false) { open(KEYS) },
            keyField,
            button("Connect", true) {
                val key = keyField.text.toString().trim()
                if (key.isEmpty()) { toast("Paste your key first"); return@button }
                p.edit().putString("provider", "openrouter").putString("api_key", key)
                    .putString("model", AgentRunner.normalizeModel(p.getString("model", AgentRunner.DEFAULT_MODEL))).apply()
                status.visibility = View.VISIBLE; status.setTextColor(TEXT2); status.text = "Checking your key…"
                val pr = AgentRunner.provider(p)
                Thread { val r = AgentRunner.test(pr); runOnUiThread {
                    if (r.startsWith("Connected")) show(Screen.SETUP) else { status.setTextColor(AMBER); status.text = r }
                } }.start()
            },
            status,
            text("Use a local or other model instead", 14f, SKY).apply { gravity = Gravity.CENTER_VERTICAL; setOnClickListener { show(Screen.SETTINGS) } })

        val all = a && m && k
        val mascot = LinearLayout(this).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(AgentOverlay.CursorView(this@AgentActivity, 1.6f), LinearLayout.LayoutParams((88 * 1.6f).toInt(), (124 * 1.6f).toInt()))
        }
        val finish = button(if (all) "Start using OpenskyKit" else "Skip for now", all) { show(Screen.HOME) }
            .apply { layoutParams = LinearLayout.LayoutParams(-1, px(52)) }
        return page(gap(24), mascot, gap(16),
            text(if (all) "You are all set" else "Let's get you set up", 26f, TEXT, true).apply { gravity = Gravity.CENTER },
            gap(8),
            text(if (all) "Tap below, then just say what you need" else "Three quick steps. Each one ticks itself off when it is done", 15f, TEXT2).apply {
                gravity = Gravity.CENTER; setLineSpacing(0f, 1.3f)
            },
            gap(24), s1, gap(12), s2, gap(12), s3, gap(24), finish)
    }

    /** A blink every few seconds, so the mascot feels present. Stops when the view is gone. */
    private fun alive(c: AgentOverlay.CursorView): View {
        val h = android.os.Handler(mainLooper)
        val tick = object : Runnable { override fun run() {
            if (!c.isAttachedToWindow) return
            c.blink = true; c.invalidate()
            h.postDelayed({ c.blink = false; c.invalidate() }, 140)
            h.postDelayed(this, 3200L + (Math.random() * 2600).toLong())
        } }
        h.postDelayed(tick, 1800)
        return c
    }

    /** Press feedback on touch-down: a small scale, back on release. */
    private fun squish(v: View) = v.setOnTouchListener { view, e ->
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start()
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> view.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
        }
        false
    }

    private fun history(): List<String> = AgentRunner.history.toList()

    /** One log line, styled by what it is: session header, what you said, what it did, the result. */
    private fun logLine(l: String, compact: Boolean = false): TextView = when {
        l.startsWith("── ") -> text(l.removePrefix("── "), 14f, TEXT, true).apply { setPadding(0, if (compact) px(4) else px(20), 0, px(4)) }
        l.startsWith("Heard:") -> text(l.removePrefix("Heard: ").trim('"'), 15f, TEXT).apply { setPadding(0, px(4), 0, px(4)) }
        l.startsWith("■") -> text(l.removePrefix("■").trim(), 14f, GREEN).apply { setPadding(0, px(4), 0, px(4)) }
        l.startsWith("?") -> text(l.removePrefix("?").trim(), 14f, AMBER).apply { setPadding(0, px(4), 0, px(4)) }
        else -> text(l.trim(), 12f, TEXT2).apply { typeface = Typeface.MONOSPACE; setLineSpacing(0f, 1.25f); setPadding(0, px(2), 0, px(2)) }
    }.apply { if (compact) { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END } }

    private fun activityScreen(): View {
        val list = col()
        fun fill() {
            list.removeAllViews()
            val sessions = mutableListOf<MutableList<String>>()
            history().forEach { if (it.startsWith("── ") || sessions.isEmpty()) sessions += mutableListOf(it) else sessions.last() += it }
            if (sessions.isEmpty()) { list.addView(card(text("Tasks you give OpenskyKit, what it heard, and each step it took show up here", 15f, MUTED).apply {
                setLineSpacing(0f, 1.3f) })); return }
            sessions.asReversed().forEachIndexed { i, lines ->
                if (i > 0) list.addView(gap(12))
                list.addView(card(*lines.map { l -> logLine(l).apply { if (l.startsWith("── ")) setPadding(0, 0, 0, px(4)) } }.toTypedArray()))
            }
        }
        fill()
        val action = if (AgentRunner.running) text("Stop", 16f, RED, true).apply {
            setPadding(px(12), px(8), px(8), px(8)); setOnClickListener { AgentRunner.stop() }
        } else text("Clear", 16f, TEXT2).apply {
            setPadding(px(12), px(8), px(8), px(8)); setOnClickListener { AgentRunner.history.clear(); fill() }
        }
        val scroll = page(bar("Activity", action), gap(4), list)
        onLogLine = { fill() }
        return scroll
    }

    private fun settings(): View {
        val voice = section("Voice",
            row("Speak replies", toggle("speak", true)),
            row("Keep listening after a task", toggle("conversation", true)),
            row("Say yes to approve sends", toggle("voice_yes", true)),
        )

        val sizeValue = value("").apply { typeface = Typeface.MONOSPACE }
        val size = SeekBar(this).apply {
            max = 20
            progressTintList = ColorStateList.valueOf(SKY); thumbTintList = ColorStateList.valueOf(TEXT)
            progressBackgroundTintList = ColorStateList.valueOf(Color.argb(60, 255, 255, 255))
            val cur = p.getFloat("cursor_scale", AgentOverlay.DEFAULT_SCALE)
            progress = ((cur - 1f) * 10).toInt().coerceIn(0, 20); sizeValue.text = "%.1f×".format(cur)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, v: Int, fromUser: Boolean) {
                    val k = 1f + v / 10f
                    sizeValue.text = "%.1f×".format(k); p.edit().putFloat("cursor_scale", k).apply(); AgentOverlay.resize(k)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
            setPadding(0, px(4), 0, px(16))
        }
        val cursor = section("Cursor", row("Size", sizeValue), size)

        val ai = section("AI model", aiModel())

        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val perms = section("Permissions",
            row("Accessibility", value(if (a11yOn) "On" else "Off", if (a11yOn) TEXT2 else AMBER), chevron = true) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            },
            row("Microphone", value(if (mic) "Allowed" else "Not allowed", if (mic) TEXT2 else AMBER), chevron = true) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            },
        )

        val about = section("About",
            row("Version", value(version)),
            row("Source code and updates", value("GitHub"), chevron = true) { open(REPO) },
            row("Licence", value("AGPL-3.0"), chevron = true) { open(LICENCE) },
            row("Setup guide", null, chevron = true) { show(Screen.SETUP) },
        )
        val note = text("© 2026 HarshKit. OpenskyKit is free software under the GNU AGPL v3, with no warranty. " +
            "You may use, study, change and share it. Changed versions must stay open under the same licence.", 12f, MUTED).apply {
            setLineSpacing(0f, 1.3f); setPadding(px(20), 0, px(20), 0)
        }
        return page(bar("Settings"), gap(8), voice, cursor, ai, perms, about, note)
    }

    /** Provider picker and its fields. Keys are never shown, only whether one is saved. */
    private fun aiModel(): View {
        val box = col()
        var kind = p.getString("provider", "openrouter") ?: "openrouter"
        val kinds = listOf("openrouter" to "OpenRouter", "compatible" to "OpenAI API", "local" to "Local")

        fun render() {
            box.removeAllViews()
            val seg = LinearLayout(this).apply {
                setPadding(px(4), px(4), px(4), px(4))
                background = GradientDrawable().apply { cornerRadius = 12 * dp; setColor(Color.argb(10, 255, 255, 255)) }
                kinds.forEach { (k, label) ->
                    val on = k == kind
                    addView(text(label, 14f, if (on) TEXT else TEXT2, on).apply {
                        gravity = Gravity.CENTER
                        background = if (on) GradientDrawable().apply { cornerRadius = 8 * dp; setColor(Color.argb(28, 255, 255, 255)) } else null
                        setOnClickListener { kind = k; render() }
                    }, LinearLayout.LayoutParams(0, px(36), 1f))
                }
            }
            box.addView(gap(12)); box.addView(seg)

            val (urlKey, keyKey, modelKey) = when (kind) {
                "compatible" -> Triple("compat_url", "compat_key", "compat_model")
                "local" -> Triple("local_url", "local_key", "local_model")
                else -> Triple(null, "api_key", "model")
            }
            val help = when (kind) {
                "compatible" -> "Any OpenAI-style API, such as OpenAI, Groq, Together or DeepSeek. Your own account and pricing apply."
                "local" -> "A model on your own network, served by Ollama, LM Studio or llama.cpp. Nothing leaves your Wi-Fi. A key is optional."
                else -> "Free models only. Anything not ending in :free is refused, so this never costs money."
            }
            box.addView(text(help, 13f, TEXT2).apply { setLineSpacing(0f, 1.3f); setPadding(px(4), px(12), px(4), px(4)) })

            fun label(s: String) = text(s, 13f, TEXT2).apply { setPadding(px(4), px(12), 0, px(6)) }
            val url = urlKey?.let { k ->
                box.addView(label("Server address"))
                field(if (kind == "local") "http://192.168.1.20:11434/v1" else "https://api.openai.com/v1", p.getString(k, "").orEmpty())
                    .also { box.addView(it) }
            }

            // Key: hidden. Shows only whether one is saved; Change swaps in an empty field.
            val saved = p.getString(keyKey, "").orEmpty()
            box.addView(label(if (kind == "local") "API key (optional)" else "API key"))
            val keyField = field(if (kind == "openrouter") "sk-or-…" else "sk-…", "", secret = true)
            val keyRow = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; minimumHeight = px(44)
                setPadding(px(14), 0, px(14), 0)
                background = surface(16 * dp, Color.argb(10, 255, 255, 255))
                addView(text("Saved · ends in ${saved.takeLast(4)}", 14f, TEXT2), LinearLayout.LayoutParams(0, -2, 1f))
                addView(text("Change", 14f, SKY, true).apply { setPadding(px(12), px(10), 0, px(10)) })
            }
            keyRow.setOnClickListener {
                val i = box.indexOfChild(keyRow); box.removeView(keyRow); box.addView(keyField, i); keyField.requestFocus()
            }
            box.addView(if (saved.isBlank()) keyField else keyRow)

            box.addView(label("Model"))
            val stored = p.getString(modelKey, if (kind == "openrouter") AgentRunner.DEFAULT_MODEL else "").orEmpty()
            val model = field(when (kind) { "local" -> "qwen2.5:7b"; "compatible" -> "gpt-4o-mini"; else -> AgentRunner.DEFAULT_MODEL },
                if (kind == "openrouter") AgentRunner.normalizeModel(stored) else stored)
            box.addView(model)

            val status = text("", 13f, TEXT2).apply { setPadding(px(4), px(12), px(4), 0); visibility = View.GONE }
            fun save(): Boolean {
                val m = model.text.toString().trim()
                val u = url?.text?.toString()?.trim()
                if ((kind == "openrouter" || (u != null && AgentRunner.isOpenRouter(u))) && !AgentRunner.isFree(m)) {
                    status.visibility = View.VISIBLE; status.setTextColor(RED); status.text = "Refused: OpenRouter models must end in :free"; return false
                }
                p.edit().apply {
                    putString("provider", kind); putString(modelKey, m)
                    if (urlKey != null) putString(urlKey, u)
                    keyField.text.toString().trim().takeIf { it.isNotEmpty() }?.let { putString(keyKey, it) }
                }.apply()
                return true
            }
            val buttons = LinearLayout(this).apply {
                setPadding(0, px(16), 0, px(12))
                addView(button("Test", false) {
                    if (!save()) return@button
                    status.visibility = View.VISIBLE; status.setTextColor(TEXT2); status.text = "Testing…"
                    val pr = AgentRunner.provider(p)
                    Thread { val r = AgentRunner.test(pr); runOnUiThread { status.setTextColor(if (r.startsWith("Connected")) GREEN else AMBER); status.text = r } }.start()
                }, LinearLayout.LayoutParams(0, px(48), 1f).apply { marginEnd = px(8) })
                addView(button("Save", true) { if (save()) { toast("Saved"); render() } }, LinearLayout.LayoutParams(0, px(48), 1f))
            }
            box.addView(status); box.addView(buttons)
        }
        render()
        return box
    }

    // ---- lifecycle --------------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dp = resources.displayMetrics.density
        window.statusBarColor = INK; window.navigationBarColor = INK
        root = FrameLayout(this).apply { setBackgroundColor(INK) }
        setContentView(root)
        show(if (needsSetup()) Screen.SETUP else Screen.HOME)
        handle(intent)
        // Android 13+ back gesture/key: inner screens go back to Home, Home leaves the app.
        if (android.os.Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { if (screen == Screen.ACTIVITY || screen == Screen.SETTINGS) show(Screen.HOME) else moveTaskToBack(true) }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handle(intent) }

    @Deprecated("Back returns to Home from inner screens")
    override fun onBackPressed() { if (screen == Screen.ACTIVITY || screen == Screen.SETTINGS) show(Screen.HOME) else super.onBackPressed() }

    private fun handle(i: Intent?) {
        // Launched as the phone's assistant (long-press side key) → go straight to listening.
        if (i?.action == Intent.ACTION_ASSIST || i?.action == Intent.ACTION_VOICE_COMMAND) { if (needsSetup()) show(Screen.SETUP) else runTask("") }
        // External callers may only PREFILL a task — the user must press Run (prevents other apps driving the phone).
        i?.getStringExtra("task")?.takeIf { it.isNotBlank() }?.let { t -> if (screen != Screen.HOME) show(Screen.HOME); task?.setText(t) }
    }

    private var firstResume = true
    override fun onResume() {
        super.onResume()
        if (firstResume) firstResume = false else if (screen != Screen.SETTINGS) show(screen)   // picks up accessibility/mic changes
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code == speechReq && res.firstOrNull() == PackageManager.PERMISSION_GRANTED) pendingTask?.let { runTask(it) }
        if (code == micReq) show(screen)
    }

    /** Blank task = start a voice session: the cursor appears and listens. */
    private fun runTask(t: String) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingTask = t; requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), speechReq); return
        }
        val err = AgentRunner.start(this, t) { runOnUiThread { onLogLine?.invoke() } }
        if (err != null) { toast(err); return }
        task?.setText("")
        moveTaskToBack(true) // agent goes home / opens the app itself
    }
}
