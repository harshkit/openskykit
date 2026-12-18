package com.mobilerun.portal.agent

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.TextView
import com.mobilerun.portal.service.MobilerunAccessibilityService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * What you see while the agent works:
 *  - a status pill at the top (tap it to stop)
 *  - a cursor that glides to each target, then pulses as it taps
 */
object AgentOverlay {
    private val main = Handler(Looper.getMainLooper())
    /** Every string our overlay shows, so the agent never reads (or taps) its own UI. */
    val ownTexts: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private fun own(t: CharSequence): CharSequence { ownTexts += t.toString(); return t }

    // Graphite glass palette shared with the app screen.
    const val INK = 0xFF0E0F11.toInt()
    const val TEXT = 0xFFEDEEF0.toInt()
    const val TEXT2 = 0xFFA3A7AE.toInt()
    const val MUTED = 0xFF6B7079.toInt()
    const val SKY = 0xFF4DA3FF.toInt()
    const val AMBER = 0xFFF2A93B.toInt()
    const val GREEN = 0xFF4CC38A.toInt()
    const val RED = 0xFFFF6B6B.toInt()
    fun glass(radius: Float, alpha: Int = 225) = GradientDrawable().apply {
        cornerRadius = radius
        setColor(Color.argb(alpha, 24, 25, 28))
        setStroke(2, Color.argb(26, 255, 255, 255))
    }
    private var pill: TextView? = null
    private var cursor: CursorView? = null
    private var cursorParams: WindowManager.LayoutParams? = null
    private const val BASE_CURSOR = 150 // px at 1×; the arrow tip sits at (TIP, TIP)
    private const val BASE_TIP = 12
    const val DEFAULT_SCALE = 1.6f
    @Volatile private var k = DEFAULT_SCALE          // user-adjustable size (Settings → Cursor size)
    private val CURSOR get() = (BASE_CURSOR * k).toInt()
    private val TIP get() = (BASE_TIP * k).toInt()

    private fun wm(): Pair<Context, WindowManager>? {
        val svc = MobilerunAccessibilityService.getInstance() ?: return null
        return svc to (svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
    }

    private fun params(w: Int, h: Int, touchable: Boolean) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START }

    fun status(text: String) = main.post {
        val (ctx, wm) = wm() ?: return@post
        val d = ctx.resources.displayMetrics.density
        val v = pill ?: TextView(ctx).apply {
            setTextColor(TEXT)
            textSize = 14f
            setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt())
            maxLines = 2
            compoundDrawablePadding = (10 * d).toInt()
            background = glass(100 * d)
            elevation = 6 * d
            setOnClickListener { AgentRunner.stop(); this.text = own("Stopping…") }
            val p = params(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, true)
            p.flags = p.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON   // no dozing mid-task
            p.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            // Sit below the status bar / camera hole.
            val sb = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
                .let { if (it > 0) ctx.resources.getDimensionPixelSize(it) else 0 }
            p.y = sb + (10 * ctx.resources.displayMetrics.density).toInt()
            wm.addView(this, p)
            pill = this
        }
        val tone = when {
            text.startsWith("Paused") -> AMBER
            text.contains("istening") -> GREEN
            text.startsWith("Stopp") || text.startsWith("Error") -> RED
            else -> SKY
        }
        v.setCompoundDrawablesRelative(GradientDrawable().apply {
            shape = GradientDrawable.OVAL; setColor(tone); setBounds(0, 0, (8 * d).toInt(), (8 * d).toInt())
        }, null, null, null)
        val full = "$text   Tap to stop"
        v.text = own(android.text.SpannableString(full).apply {
            setSpan(android.text.style.ForegroundColorSpan(MUTED), text.length, full.length, 0)
            setSpan(android.text.style.RelativeSizeSpan(0.86f), text.length, full.length, 0)
        })
    }

    fun hide() = main.post {
        val (_, wm) = wm() ?: run { pill = null; cursor = null; return@post }
        pill?.let { runCatching { wm.removeView(it) } }
        cursor?.let { runCatching { wm.removeView(it) } }
        pill = null; cursor = null; cursorParams = null
    }

    private fun ensureCursor(): Pair<CursorView, WindowManager.LayoutParams>? {
        val (ctx, wm) = wm() ?: return null
        cursor?.let { c -> cursorParams?.let { return c to it } }
        val dm = ctx.resources.displayMetrics
        k = AgentRunner.prefs(ctx).getFloat("cursor_scale", DEFAULT_SCALE)
        val c = CursorView(ctx)
        val p = params(CURSOR, CURSOR, true)
        // The cursor is also the remote control: tap = menu, drag = move it out of the way.
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragging = false
        c.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y; dragging = false
                    c.down = true; c.invalidate()
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (dragging || dx * dx + dy * dy > 400f) {
                        dragging = true
                        p.x = startX + dx.toInt(); p.y = startY + dy.toInt()
                        runCatching { wm.updateViewLayout(c, p) }
                    }
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    c.down = false; c.invalidate()
                    if (!dragging && e.actionMasked == android.view.MotionEvent.ACTION_UP) showMenu()
                }
            }
            true
        }
        p.x = dm.widthPixels / 2 - TIP; p.y = dm.heightPixels / 2 - TIP
        wm.addView(c, p)
        cursor = c; cursorParams = p
        return c to p
    }

    /** Glide the cursor to (x, y). Blocks the caller until it arrives (max ~0.6 s). */
    fun moveTo(x: Int, y: Int, durationMs: Long = 450) = animate(listOf(x to y), durationMs, DecelerateInterpolator(1.6f))

    /** Cursor follows a swipe path at the same speed as the gesture. */
    fun drag(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) {
        moveTo(x1, y1, 300)
        main.post { cursor?.down = true; cursor?.invalidate() }
        animate(listOf(x2 to y2), durationMs, LinearInterpolator(), wait = false)
        main.postDelayed({ cursor?.down = false; cursor?.invalidate() }, durationMs)
    }

    private fun animate(points: List<Pair<Int, Int>>, durationMs: Long, interp: android.animation.TimeInterpolator, wait: Boolean = true) {
        val done = CountDownLatch(1)
        main.post {
            val (_, wm) = wm() ?: run { done.countDown(); return@post }
            val (c, p) = ensureCursor() ?: run { done.countDown(); return@post }
            val sx = p.x; val sy = p.y
            val (tx, ty) = points.last()
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = durationMs
                interpolator = interp
                addUpdateListener {
                    val f = it.animatedValue as Float
                    p.x = (sx + (tx - TIP - sx) * f).toInt()
                    p.y = (sy + (ty - TIP - sy) * f).toInt()
                    runCatching { wm.updateViewLayout(c, p) }
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: android.animation.Animator) { done.countDown() }
                })
                start()
            }
        }
        if (wait) done.await(durationMs + 400, TimeUnit.MILLISECONDS)
    }

    /** Blocking Yes/No card over whatever app is open. No answer in 60 s counts as No. */
    /** Set while a Yes/No card is open, so a spoken "yes"/"no" can answer it. */
    @Volatile var pendingAnswer: ((Boolean) -> Unit)? = null
    @Volatile var voiceAnswer = true   // false: only a tap can say yes

    fun confirm(question: String): Boolean {
        val latch = CountDownLatch(1)
        var answer = false
        var card: View? = null
        main.post {
            val (ctx, wm) = wm() ?: run { latch.countDown(); return@post }
            val d = ctx.resources.displayMetrics.density
            fun btn(label: String, bg: Int, fg: Int, yes: Boolean) = TextView(ctx).apply {
                text = own(label); setTextColor(fg); textSize = 16f; gravity = Gravity.CENTER
                setPadding(0, (14 * d).toInt(), 0, (14 * d).toInt())
                background = GradientDrawable().apply { cornerRadius = 18 * d; setColor(bg) }
                setOnClickListener { answer = yes; latch.countDown() }
            }
            val col = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                val pad = (24 * d).toInt(); setPadding(pad, pad, pad, pad)
                background = glass(28 * d, 245)
                elevation = 12 * d
                addView(TextView(ctx).apply { text = own("Needs your OK"); setTextColor(TEXT2); textSize = 13f })
                addView(TextView(ctx).apply {
                    text = own(question); setTextColor(TEXT); textSize = 18f
                    setLineSpacing(0f, 1.15f)
                    setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
                })
                addView(TextView(ctx).apply {
                    text = own(if (voiceAnswer) "Tap, or say yes or no" else "Tap to answer"); setTextColor(MUTED); textSize = 13f
                    setPadding(0, 0, 0, (20 * d).toInt())
                })
                val row = android.widget.LinearLayout(ctx)
                val lp = { android.widget.LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = (6 * d).toInt(); marginEnd = (6 * d).toInt() } }
                row.addView(btn("No", Color.argb(20, 255, 255, 255), TEXT, false), lp())
                row.addView(btn("Yes, do it", TEXT, INK, true), lp())
                addView(row)
            }
            val p = params((ctx.resources.displayMetrics.widthPixels * 0.88).toInt(), WindowManager.LayoutParams.WRAP_CONTENT, true)
            p.gravity = Gravity.CENTER
            p.dimAmount = 0.45f
            p.flags = p.flags or WindowManager.LayoutParams.FLAG_DIM_BEHIND
            runCatching { wm.addView(col, p) }.onFailure { latch.countDown() }
            card = col
        }
        pendingAnswer = { yes -> answer = yes; latch.countDown() }
        latch.await(60, TimeUnit.SECONDS)
        pendingAnswer = null
        main.post { card?.let { c -> wm()?.second?.let { runCatching { it.removeView(c) } } } }
        Thread.sleep(250)
        return answer
    }

    /** Click pulse at the cursor tip. */
    fun pulse() = main.post {
        val c = cursor ?: return@post
        c.down = true; c.invalidate()
        main.postDelayed({ c.down = false; c.invalidate() }, 220)
        val (ctx, wm) = wm() ?: return@post
        val p0 = cursorParams ?: return@post
        val size = 140
        val ring = View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(60, 90, 170, 255))
                setStroke(6, Color.argb(220, 90, 170, 255))
            }
            scaleX = 0.3f; scaleY = 0.3f
        }
        val p = params(size, size, false)
        p.x = p0.x + TIP - size / 2; p.y = p0.y + TIP - size / 2
        runCatching { wm.addView(ring, p) }
        ring.animate().scaleX(1f).scaleY(1f).alpha(0f).setDuration(450)
            .withEndAction { runCatching { wm.removeView(ring) } }.start()
    }

    /** Re-create the cursor at the new size, keeping its position. */
    fun resize(scale: Float) = main.post {
        k = scale
        val (_, wm) = wm() ?: return@post
        val c = cursor ?: return@post
        val old = cursorParams
        runCatching { wm.removeView(c) }
        cursor = null; cursorParams = null
        val (_, np) = ensureCursor() ?: return@post
        if (old != null) { np.x = old.x; np.y = old.y; cursor?.let { runCatching { wm.updateViewLayout(it, np) } } }
    }

    /** Make the cursor click-through for a moment so the agent's own tap lands on the app underneath. */
    fun passThrough(on: Boolean) = main.post {
        val (_, wm) = wm() ?: return@post
        listOfNotNull(cursor, pill).forEach { v ->
            val p = v.layoutParams as? WindowManager.LayoutParams ?: return@forEach
            p.flags = if (on) p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                      else p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            runCatching { wm.updateViewLayout(v, p) }
        }
    }

    fun setPaused(paused: Boolean) = main.post { cursor?.paused = paused; cursor?.invalidate() }

    private var menu: View? = null

    /** Tap the cursor → Pause/Resume and Stop. */
    private fun showMenu() = main.post {
        val (ctx, wm) = wm() ?: return@post
        menu?.let { runCatching { wm.removeView(it) } }
        val d = ctx.resources.displayMetrics.density
        fun chip(label: String, fg: Int, onTap: () -> Unit) = TextView(ctx).apply {
            text = own(label); setTextColor(fg); textSize = 15f; gravity = Gravity.CENTER
            setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt())
            background = GradientDrawable().apply { cornerRadius = 18 * d; setColor(Color.argb(18, 255, 255, 255)) }
            setOnClickListener { onTap(); hideMenu() }
        }
        val row = android.widget.LinearLayout(ctx).apply {
            val pad = (6 * d).toInt(); setPadding(pad, pad, pad, pad)
            background = glass(24 * d, 240); elevation = 8 * d
            if (AgentRunner.paused) addView(chip("Resume", GREEN) { AgentRunner.resume() })
            else addView(chip("Pause", AMBER) { AgentRunner.pause() })
            addView(android.widget.Space(ctx), android.widget.LinearLayout.LayoutParams((6 * d).toInt(), 1))
            addView(chip("Stop", RED) { AgentRunner.stop() })
            addView(android.widget.Space(ctx), android.widget.LinearLayout.LayoutParams((6 * d).toInt(), 1))
            addView(chip("Talk", SKY) { AgentRunner.talk() })
        }
        val p = params(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, true)
        val cp = cursorParams
        p.x = ((cp?.x ?: 0) - (40 * d).toInt()).coerceAtLeast(8)
        p.y = (cp?.y ?: 0) + CURSOR
        runCatching { wm.addView(row, p) }
        menu = row
        main.postDelayed({ hideMenu() }, 5000)
    }

    private fun hideMenu() = main.post {
        menu?.let { m -> wm()?.second?.let { runCatching { it.removeView(m) } } }
        menu = null
    }

    /** Cartoon pointer: chunky rounded arrow with a face. Blue = working, amber = paused. */
    /** Pass a fixed [scale] to show the mascot inside the app; null follows the user's cursor size. */
    class CursorView(ctx: Context, private val scale: Float? = null) : View(ctx) {
        var down = false
        var paused = false
        var blink = false
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 7f
            strokeJoin = Paint.Join.ROUND; pathEffect = android.graphics.CornerPathEffect(24f)
        }
        private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(80, 0, 0, 0); pathEffect = android.graphics.CornerPathEffect(24f)
        }
        private val eye = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val pupil = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(20, 24, 40) }
        private val cheek = Paint(Paint.ANTI_ALIAS_FLAG)
        private val smile = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2.4f; strokeCap = Paint.Cap.ROUND
        }
        private val arrow = Path().apply {
            val t = BASE_TIP.toFloat()
            moveTo(t, t); lineTo(t, t + 92f); lineTo(t + 24f, t + 72f); lineTo(t + 40f, t + 104f)
            lineTo(t + 56f, t + 96f); lineTo(t + 40f, t + 66f); lineTo(t + 70f, t + 64f); close()
        }
        override fun onDraw(canvas: Canvas) {
            val s = if (down) 0.85f else 1f
            fill.shader = android.graphics.LinearGradient(0f, 0f, 70f, 110f,
                if (paused) Color.rgb(255, 196, 60) else Color.rgb(90, 170, 255),
                if (paused) Color.rgb(235, 130, 20) else Color.rgb(40, 90, 235),
                android.graphics.Shader.TileMode.CLAMP)
            fill.pathEffect = android.graphics.CornerPathEffect(24f)
            canvas.save()
            canvas.scale(scale ?: k, scale ?: k)
            canvas.scale(s, s, BASE_TIP.toFloat(), BASE_TIP.toFloat())
            canvas.save(); canvas.translate(4f, 6f); canvas.drawPath(arrow, shadow); canvas.restore()
            canvas.drawPath(arrow, fill)
            canvas.drawPath(arrow, outline)
            // face
            // Small cute face: white eyes, dark pupils with a sparkle, rosy cheeks, tiny smile.
            val ex = BASE_TIP + 13f; val ey = BASE_TIP + 48f
            if (paused || blink) {   // sleepy / blinking eyes
                pupil.strokeWidth = 3f; pupil.style = Paint.Style.STROKE; pupil.strokeCap = Paint.Cap.ROUND
                canvas.drawArc(ex - 5f, ey - 3f, ex + 5f, ey + 4f, 0f, 180f, false, pupil)
                canvas.drawArc(ex + 11f, ey - 3f, ex + 21f, ey + 4f, 0f, 180f, false, pupil)
                pupil.style = Paint.Style.FILL
            } else {
                canvas.drawCircle(ex, ey, 5.5f, eye); canvas.drawCircle(ex + 16f, ey, 5.5f, eye)
                canvas.drawCircle(ex + 1f, ey + 1f, 3.2f, pupil); canvas.drawCircle(ex + 17f, ey + 1f, 3.2f, pupil)
                canvas.drawCircle(ex + 2.2f, ey - 0.4f, 1.1f, eye); canvas.drawCircle(ex + 18.2f, ey - 0.4f, 1.1f, eye)
            }
            cheek.color = Color.argb(110, 255, 120, 150)
            canvas.drawCircle(ex - 3f, ey + 9f, 3.2f, cheek); canvas.drawCircle(ex + 19f, ey + 9f, 3.2f, cheek)
            smile.color = Color.argb(230, 20, 24, 40)
            canvas.drawArc(ex + 4f, ey + 5f, ex + 12f, ey + 11f, 20f, 140f, false, smile)
            canvas.restore()
        }
    }
}
