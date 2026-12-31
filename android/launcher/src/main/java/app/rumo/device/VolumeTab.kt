package app.rumo.device

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path as AndroidPath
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.VectorPath
import app.rumo.core.BubblePlace
import app.rumo.openRumoIntent
import app.rumo.ui.Day
import app.rumo.ui.Icons
import app.rumo.ui.Night
import app.rumo.ui.Palette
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
 * A aba de volume por cima de outros apps: uma orelha estreita presa na borda esquerda, quase transparente
 * ([TAB_ALPHA]). Tocar ou arrastar um pouco para a direita abre o controle; para cima ou para baixo muda o lugar, que fica
 * guardado. O Android não deixa uma janela só observar o dedo: a área da aba ([TOUCH_W] × [TOUCH_H]) fica com ela, e o
 * app de baixo não recebe toques ali. O controle aberto fecha sozinho depois de [HIDE_MS] ou
 * com um toque fora dele. São cartões separados que fecham na mesma altura ([PANEL_H]): o volume à esquerda e, à direita,
 * a estação com o rádio tocando (tocar abre a tela de rádio) com anterior, parar ou tocar e próxima ([TabRadio]) e o
 * botão que volta para a tela inicial do Rumo. Views comuns,
 * como o [RadarBubble]; pede a mesma permissão. Thread principal.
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
    private lateinit var playIcon: IconView
    private lateinit var radioIcon: IconView
    private lateinit var playShape: GradientDrawable
    private lateinit var home: LinearLayout
    private lateinit var homeLabel: TextView
    private val icons = ArrayList<IconView>()
    /** Enquanto o controle está aberto, acompanha a estação (os comandos respondem depois). */
    private val radioTick = object : Runnable {
        override fun run() {
            showStation()
            handler.postDelayed(this, RADIO_EVERY_MS)
        }
    }
    private val tabShape = GradientDrawable()
    private val cardShapes = ArrayList<GradientDrawable>()
    private val trackShape = GradientDrawable()
    private val buttonShapes = ArrayList<GradientDrawable>()
    // Cada texto com a sua cor da paleta do app
    private val texts = ArrayList<Pair<TextView, (Palette) -> Color>>()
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

    /** Troca entre a barra e o controle; o controle fica na altura da aba, sem encostar no topo nem no pé da tela. */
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
            // Com a aba perto do topo ou do pé da tela, o controle não cola na borda
            val margin = px(PANEL_MARGIN)
            val lowest = (screenHeight() - panel.measuredHeight - margin).coerceAtLeast(margin)
            p.y = (center - panel.measuredHeight / 2).coerceIn(margin, lowest)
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
            layoutHome(now != null)
            keepOpen()
        }
        if (now == null) return
        if (stationTitle.text.toString() != now.title) stationTitle.text = now.title
        if (stationDetail.text.toString() != now.detail) stationDetail.text = now.detail
        playIcon.icon = if (now.playing) Icons.pause else Icons.play
    }

    private fun update() {
        val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        level.text = now.toString()
        range.text = "de $max"
        fill.layoutParams = fill.layoutParams.apply { height = if (max > 0) px(TRACK_H) * now / max else 0 }
    }

    private fun applyTheme() {
        // O mesmo desenho do controle de volume do Rumo: as cores saem da paleta do app
        val p = if (night) Night else Day
        // A aba fica sobre outro app, claro ou escuro: o contorno e o ícone têm o tom oposto ao do fundo
        tabShape.setColor(p.surface.toArgb())
        tabShape.setStroke(px(1), p.text.toArgb())
        cardShapes.forEach {
            it.setColor(p.surface.toArgb())
            it.setStroke(px(1), p.line.toArgb())
        }
        trackShape.setColor(p.surface3.toArgb())
        fill.setBackgroundColor(p.accent.toArgb())
        buttonShapes.forEach { it.setColor(p.surface2.toArgb()) }
        texts.forEach { (view, color) -> view.setTextColor(color(p).toArgb()) }
        icons.forEach { it.color = p.text.toArgb() }
        playShape.setColor(p.accent.toArgb())
        playIcon.color = p.onAccent.toArgb()
        radioIcon.color = p.accentInk.toArgb()
    }

    private fun px(value: Int) = (value * ctx.resources.displayMetrics.density).roundToInt()

    private fun text(size: Int, typeface: Typeface, color: (Palette) -> Color) = TextView(ctx).apply {
        // Em pixels, para o tamanho de fonte do sistema não estourar o controle
        setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size).toFloat())
        this.typeface = typeface
        includeFontPadding = false
        gravity = Gravity.CENTER
        texts += this to color
    }

    /** Um cartão do controle, com o fundo e a borda dos cartões do Rumo. */
    private fun LinearLayout.card() {
        setPadding(px(12), px(12), px(12), px(12))
        background = GradientDrawable().apply { cornerRadius = px(28).toFloat() }.also { cardShapes += it }
        // Toque no fundo do cartão não é toque fora
        isClickable = true
    }

    private fun icon(vector: ImageVector) = IconView(ctx, vector).also { icons += it }

    @SuppressLint("ClickableViewAccessibility")
    private fun build(): FrameLayout {
        buttonShapes.clear()
        cardShapes.clear()
        texts.clear()
        icons.clear()

        // A área do toque é um pouco maior que a aba desenhada
        val round = px(TAB_W / 2).toFloat()
        val ear = FrameLayout(ctx).apply {
            background = tabShape.apply { cornerRadii = floatArrayOf(0f, 0f, round, round, round, round, 0f, 0f) }
            addView(icon(Icons.volume), FrameLayout.LayoutParams(px(20), px(20), Gravity.CENTER))
            alpha = TAB_ALPHA
        }
        tab = FrameLayout(ctx).apply {
            addView(ear, FrameLayout.LayoutParams(px(TAB_W), px(TAB_H), Gravity.START or Gravity.CENTER_VERTICAL))
            layoutParams = FrameLayout.LayoutParams(px(TOUCH_W), px(TOUCH_H))
        }
        dragTab(tab)

        level = text(44, BOLD) { it.text }.apply { fontFeatureSettings = "tnum" }
        range = text(14, MEDIUM) { it.text3 }
        fill = View(ctx)
        val track = FrameLayout(ctx).apply {
            background = trackShape.apply { cornerRadius = px(7).toFloat() }
            clipToOutline = true
            addView(fill, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 0, Gravity.BOTTOM))
        }
        fun button(vector: ImageVector, delta: Int) = FrameLayout(ctx).apply {
            background = GradientDrawable().apply { cornerRadius = px(26).toFloat() }.also { buttonShapes += it }
            addView(icon(vector), FrameLayout.LayoutParams(px(44), px(44), Gravity.CENTER))
            holdToRepeat(this, delta)
        }
        fun item(width: Int, height: Int) = LinearLayout.LayoutParams(width, height).apply { topMargin = px(10) }
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        val volume = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            card()
            // As alturas das linhas do controle do app (44 e 17)
            addView(level, item(wrap, px(44)).apply { topMargin = 0 })
            addView(track, item(px(14), px(TRACK_H)))
            addView(range, item(wrap, px(17)))
            addView(button(Icons.plus, 1), item(px(108), px(104)))
            addView(button(Icons.minus, -1), item(px(108), px(104)))
        }
        homeLabel = text(HOME_TEXT, MEDIUM) { it.text }.apply { text = "Início" }
        home = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER
            card()
            contentDescription = "Voltar para a tela inicial do Rumo"
            addView(icon(Icons.home), LinearLayout.LayoutParams(px(36), px(36)))
            addView(homeLabel, LinearLayout.LayoutParams(wrap, wrap))
            setOnClickListener {
                setOpen(false)
                goHome()
            }
        }
        station = buildStation()
        // Sem rádio, o Início fica embaixo, ao lado do volume, e o espaço vazio acima dele fecha o controle
        val right = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            addView(station, LinearLayout.LayoutParams(px(STATION_W), 0, 1f).apply { bottomMargin = px(GAP) })
            addView(home, LinearLayout.LayoutParams(px(STATION_W), px(HOME_H)))
            setOnClickListener { if (station.visibility != View.VISIBLE) setOpen(false) }
        }
        layoutHome(false)
        panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            // O vão entre os cartões também não é toque fora
            isClickable = true
            addView(volume, LinearLayout.LayoutParams(px(132), px(PANEL_H)))
            addView(right, LinearLayout.LayoutParams(wrap, px(PANEL_H)).apply { leftMargin = px(GAP) })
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

    /** O Início acompanha a largura do cartão do rádio; sem rádio, vira um cartão pequeno com o nome embaixo do ícone. */
    private fun layoutHome(withStation: Boolean) {
        home.orientation = if (withStation) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        homeLabel.layoutParams = (homeLabel.layoutParams as LinearLayout.LayoutParams).apply {
            leftMargin = if (withStation) px(14) else 0
            topMargin = if (withStation) 0 else px(6)
        }
        home.layoutParams = home.layoutParams.apply {
            width = px(if (withStation) STATION_W else HOME_ALONE)
            height = px(if (withStation) HOME_H else HOME_ALONE)
        }
    }

    private fun goHome() {
        try {
            openRumoIntent(ctx)?.let { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        } catch (e: RuntimeException) {
            log("volume: a tela inicial não abriu ($e)")
        }
    }

    /**
     * O cartão do rádio, com as letras do card da tela inicial: a estação no meio do espaço que sobra (tocar abre a tela
     * de rádio) e, embaixo, os botões anterior, parar ou tocar e próxima.
     */
    private fun buildStation(): View {
        fun shape(radius: Int) = GradientDrawable().apply { cornerRadius = px(radius).toFloat() }.also { buttonShapes += it }
        fun line(size: Int, typeface: Typeface, color: (Palette) -> Color) = text(size, typeface, color).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        stationTitle = line(27, BOLD) { it.text }
        stationDetail = line(18, MEDIUM) { it.text2 }
        radioIcon = icon(Icons.radio)
        val badge = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                cornerRadius = px(22).toFloat()
                setColor(Night.accentSoft.toArgb())
            }
            addView(radioIcon, FrameLayout.LayoutParams(px(40), px(40), Gravity.CENTER))
        }
        val name = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(badge, LinearLayout.LayoutParams(px(76), px(76)).apply { bottomMargin = px(12) })
            addView(stationTitle)
            addView(stationDetail, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = px(6) })
            setOnClickListener {
                setOpen(false)
                radio?.open()
            }
        }
        fun button(view: IconView, back: GradientDrawable = shape(26), onClick: () -> Unit) = FrameLayout(ctx).apply {
            background = back
            addView(view, FrameLayout.LayoutParams(px(34), px(34), Gravity.CENTER))
            setOnClickListener {
                onClick()
                showStation()
                keepOpen()
            }
        }
        playIcon = icon(Icons.play)
        // Em destaque, como no card da tela inicial
        playShape = GradientDrawable().apply { cornerRadius = px(26).toFloat() }
        val buttons = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            fun add(v: View, left: Int) = addView(v, LinearLayout.LayoutParams(0, px(88), 1f).apply { leftMargin = px(left) })
            add(button(icon(Icons.prev)) { radio?.previous() }, 0)
            add(button(playIcon, playShape) { radio?.playPause() }, 10)
            add(button(icon(Icons.next)) { radio?.next() }, 10)
        }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            card()
            addView(name, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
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

    /**
     * Para cima ou para baixo arrasta a aba; todo o resto abre o controle: um arraste curto para a direita, na hora, e
     * um toque, ao soltar, mesmo que o dedo escorregue. O alertas.log anota no que deu cada toque.
     */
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
                        log("volume: a aba abriu com o arraste")
                        setOpen(true)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> when {
                    done -> {}
                    moving -> {
                        prefs.edit().putFloat(PREF_Y, BubblePlace.toFraction(p.y, screenHeight() - px(TOUCH_H))).apply()
                        log("volume: a aba mudou de lugar (${dy.roundToInt()} px)")
                    }
                    e.actionMasked == MotionEvent.ACTION_UP -> {
                        log("volume: a aba abriu com o toque (dedo andou ${dx.roundToInt()}, ${dy.roundToInt()} px)")
                        setOpen(true)
                    }
                    else -> log("volume: o Android cancelou o toque na aba")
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
        /**
         * A área que aceita o toque, só um pouco maior que o desenho para tapar o mínimo do app de baixo. Encosta na
         * beirada: no multimídia o toque responde desde o primeiro pixel, e quase todos caem antes dos 30.
         */
        const val TOUCH_W = 36
        const val TOUCH_H = 120
        const val TAB_W = 28
        const val TAB_H = 96
        /** Opacidade da aba, para o app de baixo aparecer através dela. */
        const val TAB_ALPHA = 0.2f
        const val PANEL_LEFT = 24
        /** Distância mínima do controle até o topo e o pé da tela, a mesma da lateral. */
        const val PANEL_MARGIN = 24
        /** Altura do controle: o cartão do volume e a coluna do rádio com o Início fecham juntos. */
        const val PANEL_H = 452
        const val TRACK_H = 110
        /** Quanto o dedo anda para a direita para abrir sem esperar soltar. */
        const val SWIPE = 16
        const val HIDE_MS = 4_000L
        const val HIDE_RADIO_MS = 6_000L
        const val RADIO_EVERY_MS = 500L
        const val STATION_W = 300
        const val HOME_H = 88
        /** Lado do cartão do Início sem rádio. */
        const val HOME_ALONE = 116
        const val HOME_TEXT = 20
        /** Vão entre os cartões do controle. */
        const val GAP = 12
        const val REPEAT_AFTER_MS = 400L
        const val REPEAT_MS = 160L
        // As fontes das telas em Compose (peso médio e negrito)
        private val MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        private val BOLD = Typeface.create("sans-serif", Typeface.BOLD)
    }
}

/** Um ícone do app ([Icons]) numa View comum, com o mesmo desenho das telas em Compose. */
private class IconView(context: Context, icon: ImageVector) : View(context) {
    private class Stroke(val path: AndroidPath, val fill: Boolean, val width: Float)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var strokes = strokesOf(icon)

    var icon = icon
        set(value) {
            if (value === field) return
            field = value
            strokes = strokesOf(value)
            invalidate()
        }

    var color: Int
        get() = paint.color
        set(value) {
            paint.color = value
            invalidate()
        }

    private fun strokesOf(icon: ImageVector) = icon.root.filterIsInstance<VectorPath>().map {
        Stroke(PathParser().addPathNodes(it.pathData).toPath().asAndroidPath(), it.fill != null, it.strokeLineWidth)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.scale(width / icon.viewportWidth, height / icon.viewportHeight)
        for (s in strokes) {
            if (s.fill) {
                paint.style = Paint.Style.FILL
                canvas.drawPath(s.path, paint)
            }
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = s.width
            canvas.drawPath(s.path, paint)
        }
    }
}
