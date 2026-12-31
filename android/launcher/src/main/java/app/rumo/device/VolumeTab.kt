package app.rumo.device

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.rumo.core.BubblePlace
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A aba de volume por cima de outros apps: uma barra fina e translúcida na borda esquerda. Arrastar dela para a direita
 * abre o controle de volume (o mesmo gesto do menu do Rumo); para cima ou para baixo muda o lugar dela, que fica
 * guardado. O Android não deixa uma janela só observar o dedo: a área da aba ([TOUCH_W] × [TOUCH_H]) fica com ela, e o
 * app de baixo não recebe toques ali; por isso ela é estreita. O controle aberto fecha sozinho depois de [HIDE_MS] ou
 * com um toque fora dele. Views comuns, como o [RadarBubble]; pede a mesma permissão. Thread principal.
 */
class VolumeTab(context: Context, private val log: (String) -> Unit = {}) {
    private val ctx = context.applicationContext
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val prefs = ctx.getSharedPreferences("rumo", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val closePanel = Runnable { setOpen(false) }

    private var root: FrameLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private lateinit var tab: View
    private lateinit var panel: View
    private lateinit var level: TextView
    private lateinit var range: TextView
    private lateinit var fill: View
    private val tabShape = GradientDrawable()
    private val panelShape = GradientDrawable()
    private val trackShape = GradientDrawable()
    private val buttonShapes = ArrayList<GradientDrawable>()
    private val texts = ArrayList<TextView>()
    private var open = false

    /** Tema do app: controle escuro ou claro, e a barra com o contraste dele. */
    var night = true
        set(value) {
            if (value == field) return
            field = value
            if (root != null) applyTheme()
        }

    fun show() {
        if (root != null) return
        val view = build()
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Sem foco, o app de baixo continua com os toques de fora; o aviso deles serve para fechar o controle
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT,
        )
        p.gravity = Gravity.TOP or Gravity.START
        p.x = 0
        p.y = tabY()
        try {
            wm.addView(view, p)
            root = view
            params = p
        } catch (e: RuntimeException) {
            log("volume: a aba não apareceu ($e)")
        }
    }

    fun close() {
        handler.removeCallbacksAndMessages(null)
        val view = root ?: return
        root = null
        params = null
        open = false
        try {
            wm.removeView(view)
        } catch (e: IllegalArgumentException) {
            // Já tinha saído
        }
    }

    private fun screenHeight() = ctx.resources.displayMetrics.heightPixels

    private fun tabY() = BubblePlace.toPx(prefs.getFloat(PREF_Y, DEFAULT_Y), screenHeight() - px(TOUCH_H))

    /** Troca entre a barra e o controle; o controle fica na altura da barra, sem sair da tela. */
    private fun setOpen(value: Boolean) {
        val view = root ?: return
        val p = params ?: return
        handler.removeCallbacks(closePanel)
        if (value == open) return
        open = value
        tab.visibility = if (value) View.GONE else View.VISIBLE
        panel.visibility = if (value) View.VISIBLE else View.GONE
        if (value) {
            update()
            panel.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            val center = tabY() + px(TOUCH_H) / 2
            p.x = px(8)
            p.y = (center - panel.measuredHeight / 2).coerceIn(0, (screenHeight() - panel.measuredHeight).coerceAtLeast(0))
            handler.postDelayed(closePanel, HIDE_MS)
        } else {
            p.x = 0
            p.y = tabY()
        }
        wm.updateViewLayout(view, p)
    }

    /** [delta] positivo sobe um passo do volume de música, negativo desce. */
    private fun change(delta: Int) {
        try {
            audio.adjustStreamVolume(
                AudioManager.STREAM_MUSIC, if (delta > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0,
            )
        } catch (e: SecurityException) {
            log("volume: o Android não deixou mudar ($e)")
        }
        update()
        handler.removeCallbacks(closePanel)
        handler.postDelayed(closePanel, HIDE_MS)
    }

    private fun update() {
        val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        level.text = now.toString()
        range.text = "de $max"
        fill.layoutParams = fill.layoutParams.apply { height = if (max > 0) px(TRACK_H) * now / max else 0 }
    }

    private fun applyTheme() {
        // A barra fica sobre o vídeo de outro app: preenchimento translúcido com um contorno do tom oposto
        tabShape.setColor(Color.parseColor(if (night) "#66FFFFFF" else "#66111111"))
        tabShape.setStroke(px(1), Color.parseColor(if (night) "#66000000" else "#66FFFFFF"))
        panelShape.setColor(Color.parseColor(if (night) "#F211151B" else "#F7FFFFFF"))
        panelShape.setStroke(px(2), Color.parseColor(if (night) "#4B5563" else "#9AA3AE"))
        val soft = Color.parseColor(if (night) "#262D37" else "#DBE1E8")
        trackShape.setColor(soft)
        buttonShapes.forEach { it.setColor(soft) }
        texts.forEach { it.setTextColor(Color.parseColor(if (night) "#EEF2F6" else "#0C1117")) }
    }

    private fun px(value: Int) = (value * ctx.resources.displayMetrics.density).roundToInt()

    private fun text(size: Int, value: String = "") = TextView(ctx).apply {
        // Em pixels, para o tamanho de fonte do sistema não estourar o controle
        setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size).toFloat())
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        includeFontPadding = false
        gravity = Gravity.CENTER
        text = value
        texts += this
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun build(): FrameLayout {
        buttonShapes.clear()
        texts.clear()

        // A área do toque é mais larga que a barra desenhada
        val bar = View(ctx).apply { background = tabShape.apply { cornerRadius = px(6).toFloat() } }
        tab = FrameLayout(ctx).apply {
            addView(bar, FrameLayout.LayoutParams(px(BAR_W), px(BAR_H), Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = px(2) })
            layoutParams = FrameLayout.LayoutParams(px(TOUCH_W), px(TOUCH_H))
        }
        dragTab(tab)

        level = text(44)
        range = text(14)
        fill = View(ctx).apply { setBackgroundColor(ACCENT) }
        val track = FrameLayout(ctx).apply {
            background = trackShape.apply { cornerRadius = px(7).toFloat() }
            clipToOutline = true
            addView(fill, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 0, Gravity.BOTTOM))
        }
        fun button(label: String, delta: Int) = text(56, label).apply {
            background = GradientDrawable().apply { cornerRadius = px(26).toFloat() }.also { buttonShapes += it }
            holdToRepeat(this, delta)
        }
        fun item(width: Int, height: Int) = LinearLayout.LayoutParams(width, height).apply { topMargin = px(10) }
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(px(12), px(12), px(12), px(12))
            background = panelShape.apply { cornerRadius = px(28).toFloat() }
            // Toque no fundo do controle não é toque fora
            isClickable = true
            addView(level, item(wrap, wrap))
            addView(track, item(px(14), px(TRACK_H)))
            addView(range, item(wrap, wrap))
            addView(button("+", 1), item(px(108), px(104)))
            addView(button("−", -1), item(px(108), px(104)))
            visibility = View.GONE
        }

        val view = FrameLayout(ctx).apply {
            addView(tab)
            addView(panel, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
            setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_OUTSIDE && open) setOpen(false)
                false
            }
        }
        applyTheme()
        return view
    }

    /** Segurando, repete depois de um instante. */
    @SuppressLint("ClickableViewAccessibility")
    private fun holdToRepeat(button: View, delta: Int) {
        val repeat = object : Runnable {
            override fun run() {
                change(delta)
                handler.postDelayed(this, REPEAT_MS)
            }
        }
        button.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    change(delta)
                    handler.postDelayed(repeat, REPEAT_AFTER_MS)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(repeat)
            }
            true
        }
    }

    /** Para a direita abre o controle; para cima ou para baixo arrasta a aba. Um toque sem arrastar não faz nada. */
    @SuppressLint("ClickableViewAccessibility")
    private fun dragTab(view: View) {
        val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        var fromX = 0f
        var fromY = 0f
        var startY = 0
        var moving = false
        var done = false
        view.setOnTouchListener { _, e ->
            val p = params ?: return@setOnTouchListener false
            val window = root ?: return@setOnTouchListener false
            val dx = e.rawX - fromX
            val dy = e.rawY - fromY
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    fromX = e.rawX
                    fromY = e.rawY
                    startY = p.y
                    moving = false
                    done = false
                }
                MotionEvent.ACTION_MOVE -> when {
                    done -> {}
                    moving || (abs(dy) > slop * 3 && abs(dy) > abs(dx) * 1.5f) -> {
                        moving = true
                        p.y = (startY + dy.roundToInt()).coerceIn(0, (screenHeight() - px(TOUCH_H)).coerceAtLeast(0))
                        wm.updateViewLayout(window, p)
                    }
                    dx > px(SWIPE) && dx > abs(dy) -> {
                        done = true
                        setOpen(true)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (moving) {
                    prefs.edit().putFloat(PREF_Y, BubblePlace.toFraction(p.y, screenHeight() - px(TOUCH_H))).apply()
                }
            }
            true
        }
    }

    private companion object {
        /** Lugar da aba na altura da tela, de 0 a 1 (entra no backup). */
        const val PREF_Y = "volume_tab_y"
        const val DEFAULT_Y = 0.5f
        const val TOUCH_W = 32
        const val TOUCH_H = 200
        const val BAR_W = 10
        const val BAR_H = 140
        const val TRACK_H = 110
        /** Quanto o dedo anda para a direita para abrir, como no menu do Rumo. */
        const val SWIPE = 56
        const val HIDE_MS = 4_000L
        const val REPEAT_AFTER_MS = 400L
        const val REPEAT_MS = 160L
        val ACCENT = Color.parseColor("#FFB020")
    }
}
