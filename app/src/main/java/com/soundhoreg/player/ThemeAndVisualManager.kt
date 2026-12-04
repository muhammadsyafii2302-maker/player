package com.soundhoreg.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.media.audiofx.Visualizer
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.graphics.ColorUtils
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.RecyclerView
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.views.YouTubePlayerView
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

// ====================================================================== Model

data class AppTheme(
    val id: Int,
    val label: String,
    val bg: Int,
    val panel: Int,
    val text: Int,
    val textDim: Int,
    val accent: Int,
    val accent2: Int,
    val focus: Int
)

object Themes {
    val all = listOf(
        AppTheme(0, "Dark Pro Sound Rack", 0xFF0B0D10.toInt(), 0xFF1A1D22.toInt(), 0xFFE8EAED.toInt(),
            0xFF9AA0A6.toInt(), 0xFFFFB300.toInt(), 0xFFFF3D00.toInt(), 0xFF00E5FF.toInt()),
        AppTheme(1, "Neon Cyber Horeg", 0xFF07021A.toInt(), 0xFF160B33.toInt(), 0xFFF5EFFF.toInt(),
            0xFFB39DDB.toInt(), 0xFF00E5FF.toInt(), 0xFFFF2BD6.toInt(), 0xFFFFFF00.toInt()),
        AppTheme(2, "Gold Luxury Audio", 0xFF0E0A04.toInt(), 0xFF221A0C.toInt(), 0xFFF7EBCB.toInt(),
            0xFFC9B27A.toInt(), 0xFFFFD54F.toInt(), 0xFFB8860B.toInt(), 0xFFFFFFFF.toInt()),
        AppTheme(3, "Clean Minimalist", 0xFFF2F4F7.toInt(), 0xFFFFFFFF.toInt(), 0xFF1B1F24.toInt(),
            0xFF5F6368.toInt(), 0xFF1976D2.toInt(), 0xFF26C6DA.toInt(), 0xFFFF6D00.toInt())
    )

    fun byId(id: Int): AppTheme = all.firstOrNull { it.id == id } ?: all[0]
}

enum class BgEffect(val label: String) {
    NEON_WAVE("Neon Equalizer Wave"),
    CYBER_GRID("Cyber Grid"),
    PARTICLES("Floating Particles"),
    SUB_PULSE("Subwoofer Pulse"),
    OFF("Off")
}

/** Data audio yang ditampilkan view (diisi dari thread utama setiap frame). */
class VisualData {
    val spectrum = FloatArray(SPECTRUM_BANDS)
    var peakL = 0f
    var peakR = 0f
    var bass = 0f

    fun clear() {
        spectrum.fill(0f)
        peakL = 0f
        peakR = 0f
        bass = 0f
    }
}

// ====================================================================== Manager

class ThemeAndVisualManager(private val context: Context) {

    private val prefs = context.getSharedPreferences("visual_prefs", Context.MODE_PRIVATE)

    var theme: AppTheme = Themes.byId(prefs.getInt("theme", 0))
        private set

    var effect: BgEffect = BgEffect.values().getOrElse(prefs.getInt("effect", 0)) { BgEffect.NEON_WAVE }
        private set

    var panelAlpha: Float = prefs.getFloat("panel_alpha", 0.78f)
        set(v) {
            field = v.coerceIn(0f, 1f)
            prefs.edit().putFloat("panel_alpha", field).apply()
        }

    var bgDark: Float = prefs.getFloat("bg_dark", 0.35f)
        set(v) {
            field = v.coerceIn(0f, 1f)
            prefs.edit().putFloat("bg_dark", field).apply()
        }

    var autoHide: Boolean = prefs.getBoolean("auto_hide", true)
        set(v) {
            field = v
            prefs.edit().putBoolean("auto_hide", v).apply()
        }

    var hasBackground = false

    fun setTheme(id: Int) {
        theme = Themes.byId(id)
        prefs.edit().putInt("theme", theme.id).apply()
    }

    fun setEffect(e: BgEffect) {
        effect = e
        prefs.edit().putInt("effect", e.ordinal).apply()
    }

    private fun dp(v: Float): Float = v * context.resources.displayMetrics.density

    private fun rounded(fill: Int, strokePx: Int, stroke: Int, radius: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(fill)
            setStroke(strokePx, stroke)
        }

    private fun panelDrawable(): GradientDrawable =
        rounded(
            ColorUtils.setAlphaComponent(theme.panel, (panelAlpha * 255).toInt()),
            dp(1f).toInt().coerceAtLeast(1),
            ColorUtils.setAlphaComponent(theme.accent, 0x44),
            dp(14f)
        )

    /** Latar tombol/slider/input: border fokus menyala terang saat dipilih dengan D-Pad. */
    fun controlDrawable(): StateListDrawable {
        val r = dp(10f)
        return StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_focused),
                rounded(ColorUtils.setAlphaComponent(theme.focus, 0x44), dp(3f).toInt(), theme.focus, r)
            )
            addState(
                intArrayOf(android.R.attr.state_pressed),
                rounded(ColorUtils.setAlphaComponent(theme.accent, 0x70), dp(1f).toInt(), theme.accent, r)
            )
            addState(
                intArrayOf(android.R.attr.state_selected),
                rounded(ColorUtils.setAlphaComponent(theme.accent, 0x55), dp(2f).toInt(), theme.accent, r)
            )
            addState(
                intArrayOf(),
                rounded(
                    ColorUtils.setAlphaComponent(theme.text, 0x14), dp(1f).toInt(),
                    ColorUtils.setAlphaComponent(theme.text, 0x33), r
                )
            )
        }
    }

    private fun listSelector(): StateListDrawable {
        val r = dp(8f)
        val clear = ColorDrawable(Color.TRANSPARENT)
        return StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_focused),
                rounded(ColorUtils.setAlphaComponent(theme.focus, 0x33), dp(3f).toInt(), theme.focus, r)
            )
            addState(
                intArrayOf(android.R.attr.state_pressed),
                rounded(ColorUtils.setAlphaComponent(theme.accent, 0x55), dp(1f).toInt(), theme.accent, r)
            )
            addState(intArrayOf(), clear)
        }
    }

    /** Menerapkan tema ke seluruh pohon view (termasuk kontrol yang dibuat lewat kode). */
    fun applyAll(view: View) {
        if (view.id == R.id.root) view.setBackgroundColor(theme.bg)
        val tag = view.tag
        if (tag == "keep") return

        when (view) {
            is SwitchCompat -> {
                view.setTextColor(theme.text)
                view.background = controlDrawable()
            }
            is EditText -> {
                view.setTextColor(theme.text)
                view.setHintTextColor(theme.textDim)
                view.background = controlDrawable()
            }
            is SideIconView -> view.applyTheme(theme)
            is Button -> {
                view.setTextColor(theme.text)
                view.background = controlDrawable()
            }
            is TextView -> {
                view.setTextColor(
                    when (tag) {
                        "dim" -> theme.textDim
                        "title" -> theme.accent
                        else -> theme.text
                    }
                )
            }
            is SeekBar -> {
                view.progressTintList = android.content.res.ColorStateList.valueOf(theme.accent)
                view.thumbTintList = android.content.res.ColorStateList.valueOf(theme.accent)
                view.background = controlDrawable()
            }
            is ListView -> {
                view.selector = listSelector()
                view.divider = ColorDrawable(ColorUtils.setAlphaComponent(theme.text, 0x22))
                view.dividerHeight = 1
            }
            is VisualizerView -> view.applyTheme(theme)
            is VuMeterView -> view.applyTheme(theme)
            is SubwooferView -> view.applyTheme(theme)
            is ListeningWaveView -> view.applyTheme(theme)
            is BackgroundEffectView -> {
                view.effect = effect
                view.applyTheme(theme)
            }
        }
        if (tag == "panel") view.background = panelDrawable()
        if (tag == "browse") view.setBackgroundColor(ColorUtils.setAlphaComponent(theme.bg, 0xF4))

        if (view is PlayerView || view is YouTubePlayerView || view is WebView || view is RecyclerView) return
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) applyAll(view.getChildAt(i))
        }
    }

    /** Hanya memperbarui transparansi panel (dipakai saat slider digeser). */
    fun refreshPanels(view: View) {
        if (view.tag == "panel") view.background = panelDrawable()
        if (view is PlayerView || view is YouTubePlayerView || view is WebView || view is RecyclerView) return
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) refreshPanels(view.getChildAt(i))
        }
    }
}

// ====================================================================== Views

class VisualizerView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {

    var data: VisualData? = null
    private val shown = FloatArray(SPECTRUM_BANDS)
    private val peaks = FloatArray(SPECTRUM_BANDS)
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val capPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var c1 = Color.CYAN
    private var c2 = Color.MAGENTA

    fun applyTheme(t: AppTheme) {
        c1 = t.accent
        c2 = t.accent2
        capPaint.color = t.text
        rebuildShader()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShader()
    }

    private fun rebuildShader() {
        if (height > 0) {
            barPaint.shader = LinearGradient(0f, height.toFloat(), 0f, 0f, c1, c2, Shader.TileMode.CLAMP)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val src = data?.spectrum
        val w = width.toFloat()
        val h = height.toFloat()
        val slot = w / SPECTRUM_BANDS
        val gap = slot * 0.2f
        for (i in 0 until SPECTRUM_BANDS) {
            val target = src?.get(i) ?: 0f
            shown[i] = if (target > shown[i]) shown[i] + (target - shown[i]) * 0.7f else shown[i] * 0.88f
            peaks[i] = max(shown[i], peaks[i] - 0.012f)
            val left = i * slot + gap / 2f
            val right = (i + 1) * slot - gap / 2f
            canvas.drawRoundRect(left, h - shown[i] * h, right, h, 4f, 4f, barPaint)
            val py = h - peaks[i] * h
            canvas.drawRect(left, py - 3f, right, py, capPaint)
        }
    }
}

class VuMeterView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {

    var data: VisualData? = null
    private var l = 0f
    private var r = 0f
    private var pl = 0f
    private var pr = 0f
    private val segPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val segments = 28

    fun applyTheme(t: AppTheme) {
        textPaint.color = t.text
        invalidate()
    }

    private fun toPos(lin: Float): Float {
        if (lin <= 0.0001f) return 0f
        return ((20f * log10(lin) + 48f) / 48f).coerceIn(0f, 1f)
    }

    override fun onDraw(canvas: Canvas) {
        val d = data
        val tl = toPos(d?.peakL ?: 0f)
        val tr = toPos(d?.peakR ?: 0f)
        l = if (tl > l) l + (tl - l) * 0.6f else l * 0.9f
        r = if (tr > r) r + (tr - r) * 0.6f else r * 0.9f
        pl = max(l, pl - 0.008f)
        pr = max(r, pr - 0.008f)

        val density = resources.displayMetrics.density
        textPaint.textSize = 12f * density
        val labelW = 22f * density
        val w = width.toFloat() - labelW
        val rowH = (height - 4f * density) / 2f
        drawRow(canvas, "L", labelW, 0f, w, rowH, l, pl)
        drawRow(canvas, "R", labelW, rowH + 4f * density, w, rowH, r, pr)
    }

    private fun drawRow(c: Canvas, label: String, x0: Float, y0: Float, w: Float, h: Float, level: Float, peak: Float) {
        c.drawText(label, 2f, y0 + h * 0.75f, textPaint)
        val slot = w / segments
        for (s in 0 until segments) {
            val frac = (s + 1f) / segments
            val color = when {
                frac < 0.70f -> 0xFF4CAF50.toInt()
                frac < 0.88f -> 0xFFFFC107.toInt()
                else -> 0xFFF44336.toInt()
            }
            val lit = frac <= level + 0.001f || (abs(frac - peak) < 1f / segments && peak > 0.02f)
            segPaint.color = color
            segPaint.alpha = if (lit) 255 else 45
            c.drawRect(x0 + s * slot + 1f, y0, x0 + (s + 1) * slot - 1f, y0 + h, segPaint)
        }
    }
}

class SubwooferView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {

    var data: VisualData? = null
    private var s = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var accent = Color.CYAN
    private var accent2 = Color.MAGENTA
    private var panel = Color.DKGRAY

    fun applyTheme(t: AppTheme) {
        accent = t.accent
        accent2 = t.accent2
        panel = t.panel
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val bass = data?.bass ?: 0f
        s = if (bass > s) s + (bass - s) * 0.6f else s * 0.86f
        val cx = width / 2f
        val cy = height / 2f
        val rr = min(cx, cy) - 4f
        paint.style = Paint.Style.FILL
        paint.color = ColorUtils.setAlphaComponent(panel, 255)
        canvas.drawCircle(cx, cy, rr, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 4f
        paint.color = accent2
        canvas.drawCircle(cx, cy, rr, paint)
        paint.strokeWidth = 3f + 6f * s
        paint.color = ColorUtils.setAlphaComponent(accent, (120 + 135 * s).toInt().coerceAtMost(255))
        canvas.drawCircle(cx, cy, rr * (0.62f + 0.16f * s), paint)
        paint.style = Paint.Style.FILL
        paint.color = accent
        canvas.drawCircle(cx, cy, rr * (0.22f + 0.07f * s), paint)
    }
}

class ListeningWaveView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {

    private val levels = FloatArray(28)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun applyTheme(t: AppTheme) {
        paint.color = t.accent
        invalidate()
    }

    fun pushLevel(v: Float) {
        System.arraycopy(levels, 1, levels, 0, levels.size - 1)
        levels[levels.size - 1] = v.coerceIn(0f, 1f)
        invalidate()
    }

    fun clear() {
        levels.fill(0f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val slot = width.toFloat() / levels.size
        val mid = height / 2f
        for (i in levels.indices) {
            val h = max(4f, levels[i] * height)
            canvas.drawRoundRect(i * slot + 2f, mid - h / 2f, (i + 1) * slot - 2f, mid + h / 2f, 5f, 5f, paint)
        }
    }
}

/** Efek animasi latar belakang. Di-invalidate dari Choreographer MainActivity. */
class BackgroundEffectView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {

    var effect: BgEffect = BgEffect.NEON_WAVE
        set(v) {
            field = v
            invalidate()
        }
    var level = 0f

    private var c1 = Color.CYAN
    private var c2 = Color.MAGENTA
    private var smooth = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rnd = java.util.Random(7)
    private val count = 60
    private val px = FloatArray(count)
    private val py = FloatArray(count)
    private val pv = FloatArray(count)
    private val pr = FloatArray(count)
    private var lastMs = 0L

    fun applyTheme(t: AppTheme) {
        c1 = t.accent
        c2 = t.accent2
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        for (i in 0 until count) respawn(i, true)
    }

    private fun respawn(i: Int, anywhere: Boolean) {
        px[i] = rnd.nextFloat() * width
        py[i] = if (anywhere) rnd.nextFloat() * height else height + 10f
        pv[i] = 20f + rnd.nextFloat() * 60f
        pr[i] = 2f + rnd.nextFloat() * 5f
    }

    override fun onDraw(canvas: Canvas) {
        if (effect == BgEffect.OFF || width == 0) return
        smooth += (level - smooth) * (if (level > smooth) 0.5f else 0.1f)
        val nowMs = SystemClock.uptimeMillis()
        val t = nowMs / 1000f
        val dt = if (lastMs == 0L) 0.03f else ((nowMs - lastMs) / 1000f).coerceIn(0f, 0.08f)
        lastMs = nowMs
        when (effect) {
            BgEffect.NEON_WAVE -> drawWave(canvas, t)
            BgEffect.CYBER_GRID -> drawGrid(canvas, t)
            BgEffect.PARTICLES -> drawParticles(canvas, dt)
            BgEffect.SUB_PULSE -> drawPulse(canvas, t)
            BgEffect.OFF -> {}
        }
    }

    private fun drawWave(canvas: Canvas, t: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        for (k in 0 until 3) {
            path.reset()
            val y0 = h * (0.5f + 0.1f * k)
            val amp = h * (0.04f + 0.17f * smooth) * (1f - 0.2f * k)
            var x = 0f
            var first = true
            while (x <= w) {
                val y = y0 + amp * sin(x * 0.008f * (1f + k * 0.4f) + t * (1.6f + k * 0.7f)) +
                    amp * 0.4f * sin(x * 0.021f + t * 2.3f + k)
                if (first) {
                    path.moveTo(x, y)
                    first = false
                } else path.lineTo(x, y)
                x += 12f
            }
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            val col = if (k % 2 == 0) c1 else c2
            paint.strokeWidth = 14f
            paint.color = ColorUtils.setAlphaComponent(col, 40)
            canvas.drawPath(path, paint)
            paint.strokeWidth = 3.5f
            paint.color = ColorUtils.setAlphaComponent(col, 220)
            canvas.drawPath(path, paint)
        }
    }

    private fun drawGrid(canvas: Canvas, t: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        val horizon = h * 0.5f
        val cx = w / 2f
        paint.style = Paint.Style.FILL
        paint.color = ColorUtils.setAlphaComponent(c2, (60 + 90 * smooth).toInt())
        canvas.drawCircle(cx, horizon - h * 0.08f, h * 0.11f * (1f + 0.3f * smooth), paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        paint.color = ColorUtils.setAlphaComponent(c1, 190)
        for (i in -12..12) {
            canvas.drawLine(cx + i * w * 0.012f, horizon, cx + i * w / 12f * 0.95f, h, paint)
        }
        val shift = (t * 0.5f) % 1f
        for (j in 0 until 14) {
            val p = (j + shift) / 14f
            val y = horizon + (h - horizon) * p * p
            paint.color = ColorUtils.setAlphaComponent(c1, (30 + 190 * p).toInt().coerceAtMost(255))
            canvas.drawLine(0f, y, w, y, paint)
        }
        paint.strokeWidth = 3f
        paint.color = ColorUtils.setAlphaComponent(c2, (110 + 145 * smooth).toInt().coerceAtMost(255))
        canvas.drawLine(0f, horizon, w, horizon, paint)
    }

    private fun drawParticles(canvas: Canvas, dt: Float) {
        paint.style = Paint.Style.FILL
        for (i in 0 until count) {
            py[i] -= pv[i] * dt * (1f + 2.5f * smooth)
            if (py[i] < -10f) respawn(i, false)
            paint.color = ColorUtils.setAlphaComponent(if (i % 2 == 0) c1 else c2, (80 + 120 * smooth).toInt().coerceAtMost(255))
            canvas.drawCircle(px[i], py[i], pr[i] * (1f + 0.8f * smooth), paint)
        }
    }

    private fun drawPulse(canvas: Canvas, t: Float) {
        val cx = width / 2f
        val cy = height / 2f
        val maxR = hypot(cx, cy)
        paint.style = Paint.Style.FILL
        paint.color = ColorUtils.setAlphaComponent(c2, (50 + 90 * smooth).toInt().coerceAtMost(255))
        canvas.drawCircle(cx, cy, maxR * (0.12f + 0.1f * smooth), paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 6f
        for (k in 0 until 4) {
            val ph = (t * 0.35f + k * 0.25f) % 1f
            paint.color = ColorUtils.setAlphaComponent(c1, ((1f - ph) * (70 + 150 * smooth)).toInt().coerceIn(0, 255))
            canvas.drawCircle(cx, cy, ph * maxR * (0.6f + 0.4f * smooth), paint)
        }
    }
}

// ====================================================================== Audio tap (YouTube / Theater)

/**
 * Tangkapan output audio global (android.media.audiofx.Visualizer, session 0) untuk
 * visualizer pada mode YouTube/Theater. Butuh izin RECORD_AUDIO; bila gagal, pemanggil memakai simulasi.
 */
class GlobalAudioTap {
    val spectrum = FloatArray(SPECTRUM_BANDS)

    @Volatile
    var peak = 0f

    @Volatile
    var bass = 0f

    @Volatile
    var lastUpdateMs = 0L

    private var visualizer: Visualizer? = null

    val active: Boolean get() = visualizer != null

    fun fresh(): Boolean = active && SystemClock.uptimeMillis() - lastUpdateMs < 600

    fun start() {
        if (visualizer != null) return
        try {
            val v = Visualizer(0)
            v.setEnabled(false)
            val range = Visualizer.getCaptureSizeRange()
            v.setCaptureSize(min(range[1], 1024))
            v.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(vis: Visualizer?, waveform: ByteArray?, samplingRate: Int) {
                    if (waveform == null) return
                    var pk = 0
                    for (b in waveform) {
                        val a = abs((b.toInt() and 0xFF) - 128)
                        if (a > pk) pk = a
                    }
                    peak = pk / 128f
                    lastUpdateMs = SystemClock.uptimeMillis()
                }

                override fun onFftDataCapture(vis: Visualizer?, fft: ByteArray?, samplingRate: Int) {
                    if (fft == null || fft.size < 8) return
                    val n = fft.size
                    val binHz = samplingRate / 1000f / n
                    if (binHz <= 0f) return
                    for (b in 0 until SPECTRUM_BANDS) {
                        val lo = (bandEdgeHz(b) / binHz).toInt().coerceIn(1, n / 2 - 1)
                        val hi = (bandEdgeHz(b + 1) / binHz).toInt().coerceIn(lo + 1, n / 2)
                        var m = 0f
                        for (k in lo until hi) {
                            val idx = 2 * k
                            if (idx + 1 >= n) break
                            val re = fft[idx].toInt()
                            val im = fft[idx + 1].toInt()
                            val mag = sqrt((re * re + im * im).toFloat())
                            if (mag > m) m = mag
                        }
                        val db = 20f * log10(m / 128f + 1e-4f) + 10f * b / (SPECTRUM_BANDS - 1)
                        spectrum[b] = ((db + 54f) / 54f).coerceIn(0f, 1f)
                    }
                    var bs = 0f
                    for (b in 0 until 8) bs = max(bs, spectrum[b])
                    bass = bs
                    lastUpdateMs = SystemClock.uptimeMillis()
                }
            }, Visualizer.getMaxCaptureRate() / 2, true, true)
            v.setEnabled(true)
            visualizer = v
        } catch (e: Throwable) {
            try {
                visualizer?.release()
            } catch (e2: Throwable) {
            }
            visualizer = null
        }
    }

    fun stop() {
        try {
            visualizer?.setEnabled(false)
            visualizer?.release()
        } catch (e: Throwable) {
        }
        visualizer = null
    }
}
