package app.rumo.device

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import app.rumo.BuildConfig
import app.rumo.core.BubblePlace
import kotlin.math.roundToInt

/**
 * Balão por cima dos outros apps: a placa com o limite do radar e a velocidade do carro, em vermelho acima do limite.
 * Quem diz quando aparece é o [app.rumo.core.BubbleTrack]; no resto do tempo não há janela nenhuma. Pede a
 * permissão "Sobrepor a outros apps" ([allowed]). Views comuns, e não Compose: uma janela sem tela não tem o ciclo de
 * vida que o Compose exige. O toque só é do balão em cima dele: arrastar muda o lugar, que fica guardado como fração da
 * tela (vale deitado e em pé). Thread principal.
 */
class RadarBubble(context: Context, private val log: (String) -> Unit = {}) {
    private val ctx = context.applicationContext
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = ctx.getSharedPreferences("rumo", Context.MODE_PRIVATE)
    private var root: View? = null
    private var limitText: TextView? = null
    private var speedText: TextView? = null
    private var frame: GradientDrawable? = null
    private var shownOver: Boolean? = null
    private var params: WindowManager.LayoutParams? = null
    private var failed = false

    /** Mostra (ou atualiza) o limite do radar e a velocidade; [over]: acima do limite, em vermelho. */
    fun show(limit: Int, speedKmh: Int, over: Boolean) {
        if (failed) return
        val view = root ?: build().also { root = it }
        limitText?.setTextIfNew(limit.toString())
        speedText?.setTextIfNew(speedKmh.toString())
        if (over != shownOver) {
            shownOver = over
            speedText?.setTextColor(if (over) RED_ON_DARK else Color.WHITE)
            frame?.setStroke(px(2), if (over) RED else FRAME)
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
        val unit = text(18, Color.LTGRAY).apply { text = "km/h" }
        val pill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(10), px(10), px(22), px(10))
            background = GradientDrawable().apply {
                cornerRadius = px(48).toFloat()
                setColor(BACKGROUND)
                setStroke(px(2), FRAME)
            }.also { frame = it }
            addView(sign, LinearLayout.LayoutParams(px(76), px(76)))
            addView(speed, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = px(10) })
            addView(unit, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = px(6) })
        }
        limitText = sign
        speedText = speed
        drag(pill)
        return pill
    }

    @SuppressLint("ClickableViewAccessibility") // só arrasta: não há o que clicar
    private fun drag(view: View) {
        var fromX = 0f
        var fromY = 0f
        var startX = 0
        var startY = 0
        view.setOnTouchListener { v, e ->
            val p = params ?: return@setOnTouchListener false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    fromX = e.rawX
                    fromY = e.rawY
                    startX = p.x
                    startY = p.y
                }
                MotionEvent.ACTION_MOVE -> {
                    val (freeX, freeY) = free(v.width, v.height)
                    p.x = (startX + (e.rawX - fromX).roundToInt()).coerceIn(0, freeX)
                    p.y = (startY + (e.rawY - fromY).roundToInt()).coerceIn(0, freeY)
                    wm.updateViewLayout(v, p)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (p.x != startX || p.y != startY) {
                    val (freeX, freeY) = free(v.width, v.height)
                    prefs.edit()
                        .putFloat(PREF_X, BubblePlace.toFraction(p.x, freeX))
                        .putFloat(PREF_Y, BubblePlace.toFraction(p.y, freeY))
                        .apply()
                }
            }
            true
        }
    }

    companion object {
        /** Lugar do balão, de 0 a 1 em cada direção (entram no backup). */
        private const val PREF_X = "radar_bubble_x"
        private const val PREF_Y = "radar_bubble_y"
        private val RED = Color.parseColor("#DC2626")
        private val RED_ON_DARK = Color.parseColor("#FF5A52")
        private val FRAME = Color.parseColor("#4B5563")
        private val BACKGROUND = Color.parseColor("#F211151B")

        /** O dono liberou "Sobrepor a outros apps" para o Rumo. */
        fun allowed(context: Context): Boolean = Settings.canDrawOverlays(context)
    }
}
