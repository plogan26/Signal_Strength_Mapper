package com.signalmapper.app

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.view.MotionEvent
import org.osmdroid.util.TileSystem
import org.osmdroid.views.MapView
import org.osmdroid.views.Projection
import org.osmdroid.views.overlay.Overlay
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Draws the whole route in one overlay, which stays smooth with tens of thousands of points
 * (one osmdroid Polyline per color change would not).
 *
 * The line changes color halfway between two points, so each point colors the road around it.
 * Colors are drawn from best to worst: where routes overlap, the worst signal stays visible.
 */
class TrackOverlay(private val density: Float, private val onSelect: (SignalPoint?) -> Unit) : Overlay() {

    /** A point, its position in [Mercator] units, and whether a line joins it to the previous one. */
    private class Node(val point: SignalPoint, val linked: Boolean) {
        val x = Mercator.x(point.lon)
        val y = Mercator.y(point.lat)
        val level = Level.of(point.signal.level)
    }

    /** Mercator units to screen pixels. */
    private class Transform(projection: Projection) {
        val scale = TileSystem.MapSize(projection.zoomLevel)
        private val dx: Double
        private val dy: Double

        init {
            val center = projection.currentCenter
            val px = projection.toPixels(center, Point())
            dx = px.x - Mercator.x(center.longitude) * scale
            dy = px.y - Mercator.y(center.latitude) * scale
        }

        fun x(n: Node) = (n.x * scale + dx).toFloat()
        fun y(n: Node) = (n.y * scale + dy).toFloat()
    }

    /** Line ends (x1, y1, x2, y2, ...) waiting to be drawn in one color. */
    private class Lines {
        var data = FloatArray(1024)
        var size = 0
        fun add(x1: Float, y1: Float, x2: Float, y2: Float) {
            if (size + 4 > data.size) data = data.copyOf(data.size * 2)
            data[size++] = x1; data[size++] = y1; data[size++] = x2; data[size++] = y2
        }
    }

    private val nodes = ArrayList<Node>()
    var selected: SignalPoint? = null

    val points: List<SignalPoint> get() = nodes.map { it.point }
    val last: SignalPoint? get() = nodes.lastOrNull()?.point
    val isEmpty get() = nodes.isEmpty()

    private val lines = Level.entries.associateWith { Lines() }
    private val lineWidth = Tuning.LINE_WIDTH_DP * density
    private val dotRadius = 4.5f * density
    private val outlineColor = Color.parseColor("#CC20262E")
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setPoints(points: List<SignalPoint>) {
        nodes.clear()
        nodes.ensureCapacity(points.size)
        points.forEach(::add)
    }

    fun add(point: SignalPoint) {
        nodes += Node(point, last?.let { isContinuous(it, point) } ?: false)
    }

    /** West, north, east, south in [Mercator] units, or null when there are no points. */
    fun bounds(): DoubleArray? {
        if (nodes.isEmpty()) return null
        val b = doubleArrayOf(1.0, 1.0, 0.0, 0.0)
        for (n in nodes) {
            b[0] = min(b[0], n.x); b[1] = min(b[1], n.y)
            b[2] = max(b[2], n.x); b[3] = max(b[3], n.y)
        }
        return b
    }

    private fun isIsolated(i: Int) = !nodes[i].linked && nodes.getOrNull(i + 1)?.linked != true

    override fun draw(canvas: Canvas, projection: Projection) {
        if (nodes.isEmpty()) return
        val t = Transform(projection)
        val w = canvas.width.toFloat()
        val h = canvas.height.toFloat()

        lines.values.forEach { it.size = 0 }
        var from = nodes[0]
        var fromX = t.x(from)
        var fromY = t.y(from)
        for (i in 1 until nodes.size) {
            val to = nodes[i]
            val toX = t.x(to)
            val toY = t.y(to)
            if (to.linked) {
                // When zoomed out, merge points that would land on the same pixels.
                val lineGoesOn = nodes.getOrNull(i + 1)?.linked == true
                if (lineGoesOn && to.level == from.level && hypot(toX - fromX, toY - fromY) < 2f) continue
                val visible = max(fromX, toX) >= -lineWidth && min(fromX, toX) <= w + lineWidth &&
                    max(fromY, toY) >= -lineWidth && min(fromY, toY) <= h + lineWidth
                if (visible) {
                    if (from.level == to.level) {
                        lines.getValue(to.level).add(fromX, fromY, toX, toY)
                    } else {
                        val midX = (fromX + toX) / 2
                        val midY = (fromY + toY) / 2
                        lines.getValue(from.level).add(fromX, fromY, midX, midY)
                        lines.getValue(to.level).add(midX, midY, toX, toY)
                    }
                }
            }
            from = to
            fromX = toX
            fromY = toY
        }

        linePaint.color = Color.parseColor("#20262E")
        linePaint.strokeWidth = lineWidth + 2.5f * density
        lines.values.forEach { canvas.drawLines(it.data, 0, it.size, linePaint) }
        linePaint.strokeWidth = lineWidth
        for ((level, l) in lines) {
            linePaint.color = level.color
            canvas.drawLines(l.data, 0, l.size, linePaint)
        }

        for (i in nodes.indices) {
            if (!isIsolated(i)) continue
            val x = t.x(nodes[i])
            val y = t.y(nodes[i])
            if (x < -dotRadius || y < -dotRadius || x > w + dotRadius || y > h + dotRadius) continue
            drawDot(canvas, x, y, dotRadius, 1.25f * density, outlineColor, nodes[i].level.color)
        }

        selected?.let { s ->
            val n = Node(s, false)
            val x = t.x(n)
            val y = t.y(n)
            drawDot(canvas, x, y, 11 * density, 2 * density, outlineColor, Color.WHITE)
            drawDot(canvas, x, y, 7 * density, 0f, 0, n.level.color)
        }
    }

    private fun drawDot(c: Canvas, x: Float, y: Float, r: Float, outline: Float, outlineColor: Int, color: Int) {
        if (outline > 0) {
            fillPaint.color = outlineColor
            c.drawCircle(x, y, r + outline, fillPaint)
        }
        fillPaint.color = color
        c.drawCircle(x, y, r, fillPaint)
    }

    /**
     * Distance is measured to the line, not only to the points: zoomed in at highway speed, the
     * points are far apart, and a tap on the line between two of them should still count.
     */
    override fun onSingleTapConfirmed(e: MotionEvent, mapView: MapView): Boolean {
        if (nodes.isEmpty()) return false
        val t = Transform(mapView.projection)
        var best = Tuning.TAP_RADIUS_DP * density
        var hit: Node? = null
        var prev: Node? = null
        for (n in nodes) {
            val x = t.x(n)
            val y = t.y(n)
            val p = prev
            if (n.linked && p != null) {
                val px = t.x(p)
                val py = t.y(p)
                val lengthSquared = (x - px) * (x - px) + (y - py) * (y - py)
                val along = if (lengthSquared == 0f) 1f
                else (((e.x - px) * (x - px) + (e.y - py) * (y - py)) / lengthSquared).coerceIn(0f, 1f)
                val d = hypot(e.x - (px + along * (x - px)), e.y - (py + along * (y - py)))
                if (d < best) {
                    best = d
                    hit = if (along < 0.5f) p else n
                }
            } else {
                val d = hypot(e.x - x, e.y - y)
                if (d < best) {
                    best = d
                    hit = n
                }
            }
            prev = n
        }
        selected = hit?.point
        mapView.invalidate()
        onSelect(selected)
        return true
    }
}
