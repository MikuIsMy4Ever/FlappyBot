package ru.flappybot.app

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** First-pass detector for the supplied blue-pipe / blue-bird game skin. */
object FrameDetector {
    data class Result(val birdY: Float, val gapCenterY: Float, val pipeX: Int, val confidence: Float)

    fun detect(bitmap: Bitmap): Result? {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 100 || h < 200) return null
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        // Locate the bird's red Santa hat in the left half, excluding the top HUD.
        val binsX = 12
        val binsY = 18
        val redBins = IntArray(binsX * binsY)
        val x0 = (w * 0.02f).toInt()
        val x1 = (w * 0.48f).toInt()
        val y0 = (h * 0.18f).toInt()
        val y1 = (h * 0.88f).toInt()
        for (y in y0 until y1 step 2) for (x in x0 until x1 step 2) {
            val c = pixels[y * w + x]
            val r = (c shr 16) and 255
            val g = (c shr 8) and 255
            val b = c and 255
            if (r > 155 && g < 105 && b < 105) {
                val bx = ((x - x0).toFloat() / max(1, x1 - x0) * binsX).toInt().coerceIn(0, binsX - 1)
                val by = ((y - y0).toFloat() / max(1, y1 - y0) * binsY).toInt().coerceIn(0, binsY - 1)
                redBins[by * binsX + bx]++
            }
        }
        var bestBin = -1
        var bestCount = 0
        redBins.forEachIndexed { i, n -> if (n > bestCount) { bestCount = n; bestBin = i } }
        if (bestBin < 0 || bestCount < 5) return null
        val hatY = y0 + ((bestBin / binsX + 0.5f) / binsY * (y1 - y0))
        val birdY = (hatY + h * 0.025f).coerceIn(0f, h.toFloat())

        // A pipe column has a long, nearly continuous vertical run of cyan/blue pixels.
        // Sample columns and keep the nearest one to the right of the bird.
        val candidates = ArrayList<Pair<Int, Int>>()
        val startX = (w * 0.22f).toInt()
        val endX = (w * 0.96f).toInt()
        val stepX = max(2, w / 220)
        for (x in startX until endX step stepX) {
            val runs = ArrayList<Pair<Int, Int>>()
            var runStart = -1
            var lastY = -1
            for (y in (h * 0.08f).toInt() until (h * 0.94f).toInt() step 2) {
                val c = pixels[y * w + x]
                val r = (c shr 16) and 255
                val g = (c shr 8) and 255
                val b = c and 255
                val cyan = (b > 105 && g > 90 && r < 105 && b > r + 25 && g > r + 20)
                if (cyan) {
                    if (runStart < 0) runStart = y
                    lastY = y
                } else if (runStart >= 0) {
                    if (lastY - runStart > h * 0.075f) runs.add(runStart to lastY)
                    runStart = -1
                }
            }
            if (runStart >= 0 && lastY - runStart > h * 0.075f) runs.add(runStart to lastY)
            for (i in 0 until runs.size - 1) {
                val top = runs[i]
                val bottom = runs[i + 1]
                val gap = bottom.first - top.second
                if (gap in (h * 0.09f).toInt()..(h * 0.48f).toInt()) {
                    candidates.add(x to ((top.second + bottom.first) / 2))
                    break
                }
            }
        }
        if (candidates.isEmpty()) return null
        val pipe = candidates.minByOrNull { if (it.first >= w * 0.38f) it.first else Int.MAX_VALUE } ?: return null
        return Result(birdY, pipe.second.toFloat(), pipe.first, min(1f, bestCount / 20f))
    }
}
