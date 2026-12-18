package com.msaluck.pokerface

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Semicircular gauge: green (poker face) to red (tell). Animates toward its target. */
class TellMeterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var target = 0f
    private var shown = 0f
    private var threshold = Game.DEFAULT_THRESHOLD

    private val density = resources.displayMetrics.density
    private val stroke = 18f * density
    private val arc = RectF()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND
        color = Color.argb(50, 255, 255, 255)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND
    }
    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; strokeWidth = 4f * density; strokeCap = Paint.Cap.ROUND
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; strokeWidth = 3f * density
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER; textSize = 40f * density
        isFakeBoldText = true
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 255, 255, 255); textAlign = Paint.Align.CENTER; textSize = 13f * density
    }

    fun setValue(value: Int) {
        target = value.coerceIn(0, 100).toFloat()
        invalidate()
    }

    fun setThreshold(value: Int) {
        threshold = value
        invalidate()
    }

    fun snapTo(value: Int) {
        target = value.coerceIn(0, 100).toFloat(); shown = target; invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (w * 0.62f).toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val r = min(w / 2f, h.toFloat() * 0.9f) - stroke
        val cx = w / 2f
        val cy = h * 0.9f
        arc.set(cx - r, cy - r, cx + r, cy + r)
        // Sweep from left (180 deg) to right (360 deg): green -> amber -> red.
        fillPaint.shader = SweepGradient(
            cx, cy,
            intArrayOf(Color.parseColor("#E53935"), Color.parseColor("#43A047"),
                Color.parseColor("#43A047"), Color.parseColor("#FFB300"), Color.parseColor("#E53935")),
            floatArrayOf(0f, 0.5f, 0.55f, 0.8f, 1f),
        )
    }

    override fun onDraw(canvas: Canvas) {
        shown += (target - shown) * 0.15f
        if (abs(target - shown) > 0.3f) postInvalidateOnAnimation() else shown = target

        canvas.drawArc(arc, 180f, 180f, false, trackPaint)
        canvas.drawArc(arc, 180f, 180f * shown / 100f, false, fillPaint)

        val cx = arc.centerX()
        val cy = arc.centerY()
        val r = arc.width() / 2f

        // Threshold tick: where the phone starts saying "BLUFF".
        val ta = Math.toRadians(180.0 + 180.0 * threshold / 100.0)
        canvas.drawLine(
            cx + (r - stroke) * cos(ta).toFloat(), cy + (r - stroke) * sin(ta).toFloat(),
            cx + (r + stroke) * cos(ta).toFloat(), cy + (r + stroke) * sin(ta).toFloat(),
            tickPaint,
        )

        val a = Math.toRadians(180.0 + 180.0 * shown / 100.0)
        canvas.drawLine(cx, cy, cx + (r - stroke * 1.5f) * cos(a).toFloat(),
            cy + (r - stroke * 1.5f) * sin(a).toFloat(), needlePaint)
        canvas.drawCircle(cx, cy, 6f * density, needlePaint)

        canvas.drawText(shown.toInt().toString(), cx, cy - r * 0.35f, valuePaint)
        canvas.drawText(context.getString(R.string.meter_label), cx, cy - r * 0.35f + 20f * density, labelPaint)
    }
}
