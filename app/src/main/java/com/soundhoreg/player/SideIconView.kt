package com.soundhoreg.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.AttributeSet
import android.widget.Button
import androidx.core.graphics.ColorUtils
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

enum class IconKind {
    SEARCH, HOME, LOCAL, YOUTUBE, WEB, TV, MIC, SPEAKER, SETTINGS, PREV, NEXT, PLAY, PAUSE
}

/**
 * Tombol ikon bulat bergaya YouTube TV. Ikon digambar lewat Canvas (tanpa file gambar).
 * - onVideo: ikon putih di atas video (OSD)
 * - filled : lingkaran putih (tombol utama play/pause)
 */
class SideIconView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    Button(context, attrs) {

    var kind: IconKind = IconKind.HOME
        set(v) {
            field = v
            invalidate()
        }

    var muted = false
        set(v) {
            field = v
            invalidate()
        }

    var onVideo = false
    var filled = false

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()
    private var colorNormal = Color.LTGRAY
    private var colorSelected = Color.WHITE

    init {
        isFocusable = true
        text = ""
    }

    private fun oval(fill: Int, strokePx: Int, strokeColor: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
            if (strokePx > 0) setStroke(strokePx, strokeColor)
        }

    fun applyTheme(t: AppTheme) {
        val d = resources.displayMetrics.density
        colorNormal = if (onVideo) Color.WHITE else t.text
        colorSelected = if (onVideo) Color.WHITE else t.accent
        val normalFill = when {
            filled -> Color.WHITE
            onVideo -> 0x33FFFFFF
            else -> Color.TRANSPARENT
        }
        val sl = StateListDrawable()
        sl.addState(
            intArrayOf(android.R.attr.state_focused),
            oval(ColorUtils.setAlphaComponent(t.focus, 0x55), (3 * d).toInt(), t.focus)
        )
        sl.addState(
            intArrayOf(android.R.attr.state_pressed),
            oval(ColorUtils.setAlphaComponent(t.accent, 0x70), 0, t.accent)
        )
        sl.addState(
            intArrayOf(android.R.attr.state_selected),
            oval(ColorUtils.setAlphaComponent(t.accent, 0x30), 0, t.accent)
        )
        sl.addState(intArrayOf(), oval(normalFill, 0, Color.TRANSPARENT))
        background = sl
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) * (if (filled) 0.22f else 0.25f)
        val color = when {
            filled -> 0xFF111111.toInt()
            isSelected -> colorSelected
            else -> colorNormal
        }
        paint.color = color
        paint.strokeWidth = min(width, height) * 0.065f
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.style = Paint.Style.STROKE

        when (kind) {
            IconKind.SEARCH -> {
                canvas.drawCircle(cx - r * 0.15f, cy - r * 0.15f, r * 0.7f, paint)
                canvas.drawLine(cx + r * 0.35f, cy + r * 0.35f, cx + r * 0.95f, cy + r * 0.95f, paint)
            }
            IconKind.HOME -> {
                path.reset()
                path.moveTo(cx - r * 0.75f, cy + r * 0.9f)
                path.lineTo(cx - r * 0.75f, cy - r * 0.05f)
                path.lineTo(cx, cy - r * 0.9f)
                path.lineTo(cx + r * 0.75f, cy - r * 0.05f)
                path.lineTo(cx + r * 0.75f, cy + r * 0.9f)
                path.close()
                canvas.drawPath(path, paint)
            }
            IconKind.LOCAL -> {
                rect.set(cx - r, cy - r * 0.55f, cx + r, cy + r * 0.8f)
                canvas.drawRoundRect(rect, r * 0.2f, r * 0.2f, paint)
                path.reset()
                path.moveTo(cx - r, cy - r * 0.55f)
                path.lineTo(cx - r, cy - r * 0.9f)
                path.lineTo(cx - r * 0.2f, cy - r * 0.9f)
                path.lineTo(cx + r * 0.05f, cy - r * 0.55f)
                canvas.drawPath(path, paint)
            }
            IconKind.YOUTUBE -> {
                rect.set(cx - r * 1.1f, cy - r * 0.75f, cx + r * 1.1f, cy + r * 0.75f)
                canvas.drawRoundRect(rect, r * 0.4f, r * 0.4f, paint)
                paint.style = Paint.Style.FILL
                path.reset()
                path.moveTo(cx - r * 0.3f, cy - r * 0.4f)
                path.lineTo(cx + r * 0.5f, cy)
                path.lineTo(cx - r * 0.3f, cy + r * 0.4f)
                path.close()
                canvas.drawPath(path, paint)
            }
            IconKind.WEB -> {
                canvas.drawCircle(cx, cy, r, paint)
                rect.set(cx - r * 0.45f, cy - r, cx + r * 0.45f, cy + r)
                canvas.drawOval(rect, paint)
                canvas.drawLine(cx - r, cy, cx + r, cy, paint)
            }
            IconKind.TV -> {
                rect.set(cx - r * 1.05f, cy - r * 0.8f, cx + r * 1.05f, cy + r * 0.55f)
                canvas.drawRoundRect(rect, r * 0.2f, r * 0.2f, paint)
                canvas.drawLine(cx - r * 0.5f, cy + r * 0.95f, cx + r * 0.5f, cy + r * 0.95f, paint)
                canvas.drawLine(cx, cy + r * 0.55f, cx, cy + r * 0.95f, paint)
            }
            IconKind.MIC -> {
                rect.set(cx - r * 0.35f, cy - r * 0.95f, cx + r * 0.35f, cy + r * 0.2f)
                canvas.drawRoundRect(rect, r * 0.35f, r * 0.35f, paint)
                rect.set(cx - r * 0.7f, cy - r * 0.55f, cx + r * 0.7f, cy + r * 0.6f)
                canvas.drawArc(rect, 0f, 180f, false, paint)
                canvas.drawLine(cx, cy + r * 0.6f, cx, cy + r * 0.98f, paint)
            }
            IconKind.SPEAKER -> {
                path.reset()
                path.moveTo(cx - r, cy - r * 0.3f)
                path.lineTo(cx - r * 0.5f, cy - r * 0.3f)
                path.lineTo(cx, cy - r * 0.8f)
                path.lineTo(cx, cy + r * 0.8f)
                path.lineTo(cx - r * 0.5f, cy + r * 0.3f)
                path.lineTo(cx - r, cy + r * 0.3f)
                path.close()
                canvas.drawPath(path, paint)
                if (muted) {
                    canvas.drawLine(cx + r * 0.3f, cy - r * 0.45f, cx + r * 1.0f, cy + r * 0.45f, paint)
                    canvas.drawLine(cx + r * 1.0f, cy - r * 0.45f, cx + r * 0.3f, cy + r * 0.45f, paint)
                } else {
                    rect.set(cx - r * 0.3f, cy - r * 0.45f, cx + r * 0.7f, cy + r * 0.45f)
                    canvas.drawArc(rect, -55f, 110f, false, paint)
                    rect.set(cx - r * 0.3f, cy - r * 0.85f, cx + r * 1.1f, cy + r * 0.85f)
                    canvas.drawArc(rect, -55f, 110f, false, paint)
                }
            }
            IconKind.SETTINGS -> {
                canvas.drawCircle(cx, cy, r * 0.5f, paint)
                for (i in 0 until 8) {
                    val a = Math.PI * 2.0 * i / 8.0
                    val x1 = cx + (cos(a) * r * 0.75f).toFloat()
                    val y1 = cy + (sin(a) * r * 0.75f).toFloat()
                    val x2 = cx + (cos(a) * r * 1.0f).toFloat()
                    val y2 = cy + (sin(a) * r * 1.0f).toFloat()
                    canvas.drawLine(x1, y1, x2, y2, paint)
                }
            }
            IconKind.PREV -> {
                paint.style = Paint.Style.FILL
                rect.set(cx - r * 0.85f, cy - r * 0.7f, cx - r * 0.55f, cy + r * 0.7f)
                canvas.drawRect(rect, paint)
                path.reset()
                path.moveTo(cx + r * 0.8f, cy - r * 0.7f)
                path.lineTo(cx - r * 0.4f, cy)
                path.lineTo(cx + r * 0.8f, cy + r * 0.7f)
                path.close()
                canvas.drawPath(path, paint)
            }
            IconKind.NEXT -> {
                paint.style = Paint.Style.FILL
                rect.set(cx + r * 0.55f, cy - r * 0.7f, cx + r * 0.85f, cy + r * 0.7f)
                canvas.drawRect(rect, paint)
                path.reset()
                path.moveTo(cx - r * 0.8f, cy - r * 0.7f)
                path.lineTo(cx + r * 0.4f, cy)
                path.lineTo(cx - r * 0.8f, cy + r * 0.7f)
                path.close()
                canvas.drawPath(path, paint)
            }
            IconKind.PLAY -> {
                paint.style = Paint.Style.FILL
                path.reset()
                path.moveTo(cx - r * 0.5f, cy - r * 0.8f)
                path.lineTo(cx + r * 0.85f, cy)
                path.lineTo(cx - r * 0.5f, cy + r * 0.8f)
                path.close()
                canvas.drawPath(path, paint)
            }
            IconKind.PAUSE -> {
                paint.style = Paint.Style.FILL
                rect.set(cx - r * 0.6f, cy - r * 0.8f, cx - r * 0.15f, cy + r * 0.8f)
                canvas.drawRect(rect, paint)
                rect.set(cx + r * 0.15f, cy - r * 0.8f, cx + r * 0.6f, cy + r * 0.8f)
                canvas.drawRect(rect, paint)
            }
        }
    }
}
