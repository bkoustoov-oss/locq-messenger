package com.locq.messenger

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

class AudioMeterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var level = 0f
    private var active = false

    private val idlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1E293B")
    }
    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#10B981")
    }
    private val peakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#06B6D4")
    }

    fun setAudioLevel(rmsNorm: Float, isActive: Boolean) {
        level = rmsNorm.coerceIn(0f, 1f)
        active = isActive
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bars = 16
        val gap = 8f
        val barW = (width - gap * (bars - 1)) / bars
        if (barW <= 0) return

        val litBars = if (active) (level * bars).toInt().coerceAtLeast(2) else 0
        for (i in 0 until bars) {
            val left = i * (barW + gap)
            val right = left + barW
            val p = when {
                !active || i >= litBars -> idlePaint
                i > bars * 0.7 -> peakPaint
                else -> activePaint
            }
            val barH = if (i < litBars) height * (0.35f + 0.65f * ((i + 1f) / bars)) else height * 0.25f
            val top = height - barH
            canvas.drawRoundRect(left, top, right, height.toFloat(), 6f, 6f, p)
        }
    }
}
