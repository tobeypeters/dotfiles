package com.example.inkwell

import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** An invented world for the "Old map" reader theme. Coordinates are in a 2000 x 790 map space. */
class FantasyMap(val land: List<FloatArray>, val mountains: List<Pair<Float, Float>>, val trees: List<Pair<Float, Float>>)

private class Isle(val cx: Float, val cy: Float, val rx: Float, val ry: Float, val mountains: Int, val trees: Int)

/** A rough oval whose edges are split and nudged a few times, which gives a jagged fantasy-map coastline. */
private fun coast(rnd: Random, i: Isle): List<Pair<Float, Float>> {
    var pts = (0 until 14).map { k ->
        val a = 2.0 * PI * k / 14
        val f = 0.65f + 0.55f * rnd.nextFloat()
        (i.cx + cos(a).toFloat() * i.rx * f) to (i.cy + sin(a).toFloat() * i.ry * f)
    }
    repeat(4) {
        pts = pts.indices.flatMap { n ->
            val p = pts[n]
            val q = pts[(n + 1) % pts.size]
            val len = sqrt((p.first - q.first) * (p.first - q.first) + (p.second - q.second) * (p.second - q.second))
            listOf(p, ((p.first + q.first) / 2 + (rnd.nextFloat() - 0.5f) * len * 0.55f) to ((p.second + q.second) / 2 + (rnd.nextFloat() - 0.5f) * len * 0.55f))
        }
    }
    return pts
}

private fun inside(poly: List<Pair<Float, Float>>, x: Float, y: Float): Boolean {
    var c = false
    var j = poly.size - 1
    for (i in poly.indices) {
        val (xi, yi) = poly[i]
        val (xj, yj) = poly[j]
        if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) c = !c
        j = i
    }
    return c
}

val fantasyMap: FantasyMap by lazy {
    val rnd = Random(11)
    val isles = listOf(
        Isle(640f, 330f, 300f, 190f, 16, 45), Isle(1350f, 300f, 340f, 190f, 16, 45), Isle(980f, 140f, 150f, 70f, 5, 14),
        Isle(1050f, 640f, 210f, 80f, 6, 16), Isle(240f, 190f, 90f, 60f, 3, 8), Isle(1740f, 120f, 110f, 60f, 3, 8),
        Isle(1860f, 380f, 80f, 55f, 2, 6), Isle(600f, 660f, 70f, 40f, 0, 5))
    val land = mutableListOf<FloatArray>()
    val mountains = mutableListOf<Pair<Float, Float>>()
    val trees = mutableListOf<Pair<Float, Float>>()
    for (isle in isles) {
        val poly = coast(rnd, isle)
        land.add(poly.flatMap { listOf(it.first, it.second) }.toFloatArray())
        fun scatter(count: Int, around: Pair<Float, Float>?, spread: Float, into: MutableList<Pair<Float, Float>>) {
            var placed = 0
            var tries = 0
            while (placed < count && tries++ < 600) {
                val x = (around?.first ?: isle.cx) + (rnd.nextFloat() - 0.5f) * 2 * (if (around == null) isle.rx else spread)
                val y = (around?.second ?: isle.cy) + (rnd.nextFloat() - 0.5f) * 2 * (if (around == null) isle.ry else spread)
                if (inside(poly, x, y)) { into.add(x to y); placed++ }
            }
        }
        val ridge = mutableListOf<Pair<Float, Float>>()
        scatter(1, null, 0f, ridge) // mountains cluster along a ridge
        ridge.firstOrNull()?.let { scatter(isle.mountains, it, 70f, mountains) }
        scatter(isle.trees, null, 0f, trees)
    }
    FantasyMap(land, mountains, trees)
}
