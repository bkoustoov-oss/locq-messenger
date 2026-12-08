package com.locq.messenger

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class MeshRadarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var peers: List<BtPeer> = emptyList()
    private var scanning = false
    private var boosted = false
    private var sweepDeg = 0f

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.parseColor("#243B55")
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        color = Color.parseColor("#1A2940")
        pathEffect = DashPathEffect(floatArrayOf(8f, 8f), 0f)
    }
    private val localPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#3B82F6")
    }
    private val peerConnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#10B981")
    }
    private val peerFoundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#06B6D4")
    }
    private val linkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.parseColor("#6610B981")
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        textSize = 26f
    }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun update(newPeers: List<BtPeer>, isScanning: Boolean, isBoosted: Boolean) {
        peers = newPeers
        scanning = isScanning
        boosted = isBoosted
        ringPaint.color = if (isBoosted) Color.parseColor("#1D4E3E") else Color.parseColor("#243B55")
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val maxR = min(cx, cy) - 24f
        if (maxR <= 0) return

        // Background circle
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#070B12")
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, maxR, bgPaint)

        // Concentric rings
        canvas.drawCircle(cx, cy, maxR * 0.33f, ringPaint)
        canvas.drawCircle(cx, cy, maxR * 0.66f, ringPaint)
        canvas.drawCircle(cx, cy, maxR, ringPaint)

        // Crosshairs
        canvas.drawLine(cx - maxR, cy, cx + maxR, cy, axisPaint)
        canvas.drawLine(cx, cy - maxR, cx, cy + maxR, axisPaint)

        // Radar sweep beam while scanning
        if (scanning) {
            sweepPaint.shader = SweepGradient(
                cx, cy,
                intArrayOf(Color.TRANSPARENT, Color.parseColor(if (boosted) "#4410B981" else "#4406B6D4")),
                floatArrayOf(0.75f, 1.0f)
            )
            canvas.save()
            canvas.rotate(sweepDeg, cx, cy)
            canvas.drawCircle(cx, cy, maxR, sweepPaint)
            canvas.restore()
            sweepDeg = (sweepDeg + 6f) % 360f
            postInvalidateDelayed(32L)
        }

        // Plot peers by RSSI strength (closer = stronger RSSI)
        peers.forEachIndexed { idx, p ->
            val angle = idx * 2.39996 - Math.PI / 2.0
            val norm = ((-p.rssi - 35).coerceIn(10, 65)) / 70f
            val r = (0.22f + norm * 0.7f) * maxR
            val px = cx + (cos(angle) * r).toFloat()
            val py = cy + (sin(angle) * r).toFloat()

            if (p.connected) {
                canvas.drawLine(cx, cy, px, py, linkPaint)
            }
            canvas.drawCircle(px, py, if (p.connected) 13f else 10f, if (p.connected) peerConnPaint else peerFoundPaint)
            val shortName = if (p.name.length > 14) p.name.take(14) + "…" else p.name
            canvas.drawText(shortName, px + 14f, py + 8f, labelPaint)
        }

        // Center Local Node
        canvas.drawCircle(cx, cy, 14f, localPaint)
        canvas.drawText("YOU", cx + 18f, cy + 9f, labelPaint)
    }
}
