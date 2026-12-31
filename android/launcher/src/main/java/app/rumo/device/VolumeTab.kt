package app.rumo.device

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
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

/** O rádio visto pela aba de volume. Quem implementa é a tela inicial, que continua viva atrás do outro app. */
interface TabRadio {
    /** Pergunta ao aparelho quem está tocando agora (a resposta chega depois, em [station]). */
    fun refresh()

    /** A estação tocando (ou parada pelo botão da aba); null sem rádio para mostrar. */
    fun station(): TabStation?
    fun previous()
    fun playPause()
    fun next()

    /** Abre a tela de rádio do Rumo. */
    fun open()
}

class TabStation(val title: String, val detail: String, val playing: Boolean)

/**
 * A aba de volume por cima de outros apps: uma barra fina e translúcida perto da borda esquerda. Arrastar dela para a
 * direita (o mesmo gesto do menu do Rumo) ou tocar abre o controle de volume; para cima ou para baixo muda o lugar, que fica
 * guardado. O Android não deixa uma janela só observar o dedo: a área da aba ([TOUCH_W] × [TOUCH_H]) fica com ela, e o
 * app de baixo não recebe toques ali. O controle aberto fecha sozinho depois de [HIDE_MS] ou
 * com um toque fora dele. Com o rádio tocando, ao lado do volume aparecem a estação (tocar abre a tela de rádio) e os
 * botões anterior, parar ou tocar e próxima ([TabRadio]). Views comuns, como o [RadarBubble]; pede a mesma permissão.
 * Thread principal.
 */
class VolumeTab(context: Context, private val radio: TabRadio? = null, private val log: (String) -> Unit = {}) {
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
    private lateinit var station: View
    private lateinit var stationTitle: TextView
    private lateinit var stationDetail: TextView
    private lateinit var playIcon: MediaIcon
    private val icons = ArrayList<MediaIcon>()
    /** Enquanto o controle está aberto, acompanha a estação (os comandos respondem depois). */
    private val radioTick = object : Runnable {
        override fun run() {
            showStation()
            handler.postDelayed(this, RADIO_EVERY_MS)
        }
    }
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
        isOpen = false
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
        handler.removeCallbacks(radioTick)
        if (value == open) return
        open = value
        isOpen = value
        tab.visibility = if (value) View.GONE else View.VISIBLE
        panel.visibility = if (value) View.VISIBLE else View.GONE
        if (value) {
            update()
            radio?.refresh()
            radioTick.run()
            panel.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            val center = tabY() + px(TOUCH_H) / 2
            p.x = px(PANEL_LEFT)
            p.y = (center - panel.measuredHeight / 2).coerceIn(0, (screenHeight() - panel.measuredHeight).coerceAtLeast(0))
            keepOpen()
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
        keepOpen()
    }

    /** Conta de novo o tempo para o controle fechar (mais longo com o rádio, que pede leitura). */
    private fun keepOpen() {
        handler.removeCallbacks(closePanel)
        handler.postDelayed(closePanel, if (station.visibility == View.VISIBLE) HIDE_RADIO_MS else HIDE_MS)
    }

    private fun showStation() {
        val now = radio?.station()
        val visibility = if (now == null) View.GONE else View.VISIBLE
        if (station.visibility != visibility) {
            station.visibility = visibility
            keepOpen()
        }
        if (now == null) return
        if (stationTitle.text.toString() != now.title) stationTitle.text = now.title
        if (stationDetail.text.toString() != now.detail) stationDetail.text = now.detail
        playIcon.shape = if (now.playing) MediaShape.PAUSE else MediaShape.PLAY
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
        val ink = Color.parseColor(if (night) "#EEF2F6" else "#0C1117")
        texts.forEach { it.setTextColor(ink) }
        icons.forEach { it.color = ink }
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
        icons.clear()

        // A área do toque é mais larga que a barra desenhada
        val bar = View(ctx).apply { background = tabShape.apply { cornerRadius = px(6).toFloat() } }
        tab = FrameLayout(ctx).apply {
            addView(bar, FrameLayout.LayoutParams(px(BAR_W), px(BAR_H), Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = px(BAR_LEFT) })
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
        val volume = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(level, item(wrap, wrap))
            addView(track, item(px(14), px(TRACK_H)))
            addView(range, item(wrap, wrap))
            addView(button("+", 1), item(px(108), px(104)))
            addView(button("−", -1), item(px(108), px(104)))
        }
        station = buildStation()
        panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(12), px(12), px(12), px(12))
            background = panelShape.apply { cornerRadius = px(28).toFloat() }
            // Toque no fundo do controle não é toque fora
            isClickable = true
            addView(volume)
            addView(station, LinearLayout.LayoutParams(px(STATION_W), LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = px(12) })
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

    /** A estação (tocar abre a tela de rádio) e os botões anterior, parar ou tocar e próxima. */
    private fun buildStation(): View {
        fun shape(radius: Int) = GradientDrawable().apply { cornerRadius = px(radius).toFloat() }.also { buttonShapes += it }
        fun line(size: Int) = text(size).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        stationTitle = line(36)
        stationDetail = line(20).apply { alpha = 0.7f }
        val name = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(px(16), px(16), px(16), px(16))
            minimumHeight = px(150)
            background = shape(26)
            addView(stationTitle)
            addView(stationDetail, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = px(8) })
            setOnClickListener {
                setOpen(false)
                radio?.open()
            }
        }
        fun button(icon: MediaIcon, onClick: () -> Unit) = FrameLayout(ctx).apply {
            background = shape(26)
            addView(icon, FrameLayout.LayoutParams(px(40), px(40), Gravity.CENTER))
            setOnClickListener {
                onClick()
                showStation()
                keepOpen()
            }
        }
        fun icon(shape: MediaShape) = MediaIcon(ctx, shape).also { icons += it }
        playIcon = icon(MediaShape.PLAY)
        val buttons = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            fun add(v: View, left: Int) = addView(v, LinearLayout.LayoutParams(0, px(104), 1f).apply { leftMargin = px(left) })
            add(button(icon(MediaShape.PREVIOUS)) { radio?.previous() }, 0)
            add(button(playIcon) { radio?.playPause() }, 10)
            add(button(icon(MediaShape.NEXT)) { radio?.next() }, 10)
        }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(name, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = px(10) })
            visibility = View.GONE
        }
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
                    // Onde o toque pegou: se a beirada da tela falhar, o alertas.log mostra a partir de onde funciona
                    log("volume: toque na aba em x=${e.rawX.roundToInt()}")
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
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> when {
                    moving -> prefs.edit().putFloat(PREF_Y, BubblePlace.toFraction(p.y, screenHeight() - px(TOUCH_H))).apply()
                    // Um toque simples também abre: perto da beirada o arraste nem sempre é reconhecido
                    !done && e.actionMasked == MotionEvent.ACTION_UP && abs(dx) <= slop * 2 && abs(dy) <= slop * 2 -> setOpen(true)
                }
            }
            true
        }
    }

    companion object {
        /** O controle está aberto agora (para a medição de desempenho). */
        var isOpen = false
            private set

        /** Lugar da aba na altura da tela, de 0 a 1 (entra no backup). */
        const val PREF_Y = "volume_tab_y"
        const val DEFAULT_Y = 0.5f
        /** A aba fica afastada da beirada: nos primeiros pixels o toque do multimídia falha. */
        const val TOUCH_W = 72
        const val BAR_LEFT = 28
        const val PANEL_LEFT = 24
        const val TOUCH_H = 200
        const val BAR_W = 10
        const val BAR_H = 140
        const val TRACK_H = 110
        /** Quanto o dedo anda para a direita para abrir, como no menu do Rumo. */
        const val SWIPE = 56
        const val HIDE_MS = 4_000L
        const val HIDE_RADIO_MS = 6_000L
        const val RADIO_EVERY_MS = 500L
        const val STATION_W = 340
        const val REPEAT_AFTER_MS = 400L
        const val REPEAT_MS = 160L
        val ACCENT = Color.parseColor("#FFB020")
    }
}

private enum class MediaShape { PREVIOUS, PLAY, PAUSE, NEXT }

/** Ícone de mídia desenhado (os caracteres de mídia viram emoji em alguns aparelhos). */
private class MediaIcon(context: Context, shape: MediaShape) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    var shape = shape
        set(value) {
            if (value == field) return
            field = value
            invalidate()
        }

    var color: Int
        get() = paint.color
        set(value) {
            paint.color = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        fun bar(left: Float, right: Float) = canvas.drawRect(w * left, h * 0.1f, w * right, h * 0.9f, paint)
        fun triangle(base: Float, tip: Float) {
            path.rewind()
            path.moveTo(w * base, h * 0.1f)
            path.lineTo(w * tip, h * 0.5f)
            path.lineTo(w * base, h * 0.9f)
            path.close()
            canvas.drawPath(path, paint)
        }
        when (shape) {
            MediaShape.PLAY -> triangle(0.2f, 0.95f)
            MediaShape.PAUSE -> {
                bar(0.18f, 0.40f)
                bar(0.60f, 0.82f)
            }
            MediaShape.NEXT -> {
                triangle(0.1f, 0.72f)
                bar(0.74f, 0.9f)
            }
            MediaShape.PREVIOUS -> {
                triangle(0.9f, 0.28f)
                bar(0.1f, 0.26f)
            }
        }
    }
}
