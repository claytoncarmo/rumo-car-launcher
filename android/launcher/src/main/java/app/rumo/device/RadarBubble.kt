package app.rumo.device

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import app.rumo.BuildConfig
import app.rumo.core.BubblePlace
import app.rumo.core.BubbleView
import app.rumo.core.formatDistance
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Balão por cima dos outros apps: a placa com o limite do radar e a velocidade do carro, em vermelho acima do limite.
 * Quem diz quando aparece é o [app.rumo.core.BubbleTrack]; no resto do tempo não há janela nenhuma. Pede a
 * permissão "Sobrepor a outros apps" ([allowed]). Views comuns, e não Compose: uma janela sem tela não tem o ciclo de
 * vida que o Compose exige. O toque só é do balão em cima dele: arrastar muda o lugar, que fica guardado como fração da
 * tela (vale deitado e em pé). Um toque abre, embaixo dele, o botão "Radar não existe" ([onMissing]) por [MENU_MS];
 * [onMenu] avisa quando ele abre e fecha. Thread principal.
 */
class RadarBubble(
    context: Context,
    private val log: (String) -> Unit = {},
    private val onMenu: (Boolean) -> Unit = {},
    private val onMissing: () -> Unit = {},
) {
    private val ctx = context.applicationContext
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = ctx.getSharedPreferences("rumo", Context.MODE_PRIVATE)
    private var root: View? = null
    private var limitText: TextView? = null
    private var speedText: TextView? = null
    private var distanceText: TextView? = null
    private var unitText: TextView? = null
    private var closeText: TextView? = null
    private var frame: GradientDrawable? = null
    private var menuFrame: GradientDrawable? = null
    private var closeFrame: GradientDrawable? = null
    private var shownOver: Boolean? = null
    private var params: WindowManager.LayoutParams? = null
    private var failed = false
    private var menu: View? = null
    private val handler = Handler(Looper.getMainLooper())
    private val closeMenu = Runnable { setMenu(false) }

    /** Tema do balão, o mesmo do app: fundo preto no escuro, branco no claro. */
    var night = true
        set(value) {
            if (value == field) return
            field = value
            applyTheme()
        }

    private fun applyTheme() {
        val c = if (night) DARK else LIGHT
        frame?.setColor(c.background)
        menuFrame?.setColor(c.background)
        menuFrame?.setStroke(px(2), c.frame)
        closeFrame?.setColor(c.button)
        closeText?.setTextColor(c.text)
        unitText?.setTextColor(c.unit)
        distanceText?.setTextColor(c.text)
        applyOver(shownOver == true)
    }

    private fun applyOver(over: Boolean) {
        val c = if (night) DARK else LIGHT
        speedText?.setTextColor(if (over) c.over else c.text)
        frame?.setStroke(px(2), if (over) RED else c.frame)
    }

    /** O botão "Radar não existe" está à vista. */
    var menuOpen = false
        private set

    private fun setMenu(open: Boolean) {
        if (open == menuOpen) return
        menuOpen = open
        menu?.visibility = if (open) View.VISIBLE else View.GONE
        handler.removeCallbacks(closeMenu)
        if (open) handler.postDelayed(closeMenu, MENU_MS)
        onMenu(open)
    }

    /** Mostra (ou atualiza) o limite do radar, a velocidade (em vermelho acima do limite) e a distância até ele. */
    fun show(now: BubbleView) {
        if (failed) return
        val view = root ?: build().also { root = it }
        val over = now.over
        limitText?.setTextIfNew(now.limit.toString())
        speedText?.setTextIfNew(now.speedKmh.toString())
        // Depois de passar, a velocidade fica parada na da passagem: o texto diz por quê
        distanceText?.setTextIfNew(now.distanceM?.let(::formatDistance) ?: "passou")
        if (over != shownOver) {
            shownOver = over
            applyOver(over)
        }
        if (params != null) return
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Sem foco: o app de baixo continua com o teclado e com os toques fora do balão
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        p.gravity = Gravity.TOP or Gravity.START
        view.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val (freeX, freeY) = free(view.measuredWidth, view.measuredHeight)
        p.x = BubblePlace.toPx(prefs.getFloat(PREF_X, BubblePlace.DEFAULT_X), freeX)
        p.y = BubblePlace.toPx(prefs.getFloat(PREF_Y, BubblePlace.DEFAULT_Y), freeY)
        try {
            wm.addView(view, p)
            params = p
        } catch (e: RuntimeException) {
            // Permissão retirada, ou o firmware não deixa: não tenta de novo a cada leitura
            failed = true
            log("balão: não apareceu ($e)")
        }
    }

    fun hide() {
        if (params == null) return
        params = null
        handler.removeCallbacks(closeMenu)
        menuOpen = false
        menu?.visibility = View.GONE
        try {
            root?.let { wm.removeView(it) }
        } catch (e: IllegalArgumentException) {
            // Já tinha saído
        }
    }

    /** Espaço livre para o canto de cima à esquerda do balão, em pixels. */
    private fun free(width: Int, height: Int): Pair<Int, Int> {
        val m = ctx.resources.displayMetrics
        return (m.widthPixels - width).coerceAtLeast(0) to (m.heightPixels - height).coerceAtLeast(0)
    }

    private fun TextView.setTextIfNew(value: String) {
        if (text.toString() != value) text = value
    }

    /** No celular a tela fica mais perto e é menor. */
    private fun px(dp: Int) = (dp * ctx.resources.displayMetrics.density * (if (BuildConfig.PHONE) 0.72f else 1f)).roundToInt()

    private fun build(): View {
        fun text(size: Int, color: Int) = TextView(ctx).apply {
            // Em pixels, para o tamanho de fonte do sistema não estourar a placa
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size).toFloat())
            setTextColor(color)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            includeFontPadding = false
            gravity = Gravity.CENTER
            maxLines = 1
        }

        val sign = text(34, Color.BLACK).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
                setStroke(px(8), RED)
            }
        }
        // Três algarismos: a pílula não muda de largura ao passar de 99
        val speed = text(60, Color.WHITE).apply { minWidth = px(108) }
        val unit = text(18, Color.LTGRAY).apply {
            text = "km/h"
            gravity = Gravity.START
        }
        // Largura para "1,0 km" e "passou": a pílula não muda de tamanho enquanto o radar se aproxima
        val distance = text(28, Color.WHITE).apply {
            minWidth = px(100)
            gravity = Gravity.START
        }
        val side = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(unit)
            addView(distance, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = px(4) })
        }
        val pill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(10), px(10), px(22), px(10))
            background = GradientDrawable().apply {
                cornerRadius = px(48).toFloat()
            }.also { frame = it }
            addView(sign, LinearLayout.LayoutParams(px(76), px(76)))
            addView(speed, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = px(10) })
            addView(side, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = px(6) })
        }
        limitText = sign
        speedText = speed
        distanceText = distance
        unitText = unit

        fun button(label: String, color: Int, onClick: () -> Unit) = text(24, Color.WHITE).apply {
            text = label
            setPadding(px(24), 0, px(24), 0)
            background = GradientDrawable().apply {
                cornerRadius = px(24).toFloat()
                setColor(color)
            }
            setOnClickListener { onClick() }
        }
        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(px(10), px(10), px(10), px(10))
            background = GradientDrawable().apply {
                cornerRadius = px(32).toFloat()
            }.also { menuFrame = it }
            val close = button("Fechar", Color.TRANSPARENT) { setMenu(false) }
            closeText = close
            closeFrame = close.background as GradientDrawable
            addView(button("Radar não existe", RED) { onMissing(); setMenu(false) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, px(80)))
            addView(close, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, px(80)).apply { leftMargin = px(10) })
            visibility = View.GONE
        }
        menu = actions
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(pill, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(actions, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = px(8) })
        }
        drag(pill, column)
        // As cores que dependem do tema
        applyTheme()
        return column
    }

    /** Arrastar [pill] move a janela ([window] é a raiz dela); um toque sem arrastar abre ou fecha o botão. */
    @SuppressLint("ClickableViewAccessibility")
    private fun drag(pill: View, window: View) {
        val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        var moved = false
        var fromX = 0f
        var fromY = 0f
        var startX = 0
        var startY = 0
        pill.setOnTouchListener { _, e ->
            val p = params ?: return@setOnTouchListener false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    fromX = e.rawX
                    fromY = e.rawY
                    startX = p.x
                    startY = p.y
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> if (moved || hypot(e.rawX - fromX, e.rawY - fromY) > slop) {
                    moved = true
                    val (freeX, freeY) = free(window.width, window.height)
                    p.x = (startX + (e.rawX - fromX).roundToInt()).coerceIn(0, freeX)
                    p.y = (startY + (e.rawY - fromY).roundToInt()).coerceIn(0, freeY)
                    wm.updateViewLayout(window, p)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (!moved) {
                    if (e.actionMasked == MotionEvent.ACTION_UP) setMenu(!menuOpen)
                } else {
                    val (freeX, freeY) = free(window.width, window.height)
                    prefs.edit()
                        .putFloat(PREF_X, BubblePlace.toFraction(p.x, freeX))
                        .putFloat(PREF_Y, BubblePlace.toFraction(p.y, freeY))
                        .apply()
                }
            }
            true
        }
    }

    private class Colors(val background: Int, val frame: Int, val button: Int, val text: Int, val unit: Int, val over: Int)

    companion object {
        /** Quanto o botão "Radar não existe" fica à vista sem ser tocado. */
        private const val MENU_MS = 8_000L
        /** Lugar do balão, de 0 a 1 em cada direção (entram no backup). */
        private const val PREF_X = "radar_bubble_x"
        private const val PREF_Y = "radar_bubble_y"
        private val RED = Color.parseColor("#DC2626")
        private val DARK = Colors(
            background = Color.parseColor("#F211151B"), frame = Color.parseColor("#4B5563"), button = Color.parseColor("#4B5563"),
            text = Color.WHITE, unit = Color.LTGRAY, over = Color.parseColor("#FF5A52"),
        )
        private val LIGHT = Colors(
            background = Color.parseColor("#F7FFFFFF"), frame = Color.parseColor("#9AA3AE"), button = Color.parseColor("#DBE1E8"),
            text = Color.parseColor("#0C1117"), unit = Color.parseColor("#4B5563"), over = RED,
        )

        /** O dono liberou "Sobrepor a outros apps" para o Rumo. */
        fun allowed(context: Context): Boolean = Settings.canDrawOverlays(context)
    }
}
