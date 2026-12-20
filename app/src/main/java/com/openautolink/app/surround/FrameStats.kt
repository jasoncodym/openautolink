package com.openautolink.app.surround

/**
 * Fork addition: cheap statistics on a captured frame, to tell real camera video from a black
 * (capture-protected) window. Works on packed ARGB pixels so it is unit-testable without Android.
 */
data class FrameStats(
    val meanLuma: Double,
    /** Fraction of sampled pixels brighter than near-black. */
    val nonBlackFraction: Double,
    /** Standard deviation of luma: real video has texture, a flat fill does not. */
    val lumaStdDev: Double,
) {
    /** Heuristic: looks like actual picture content rather than black or a flat colour. */
    val looksLikeVideo: Boolean get() = nonBlackFraction > 0.5 && lumaStdDev > 12.0

    companion object {
        /**
         * Samples every [step]th pixel in the centre region (the middle [centreFraction] of each
         * dimension), where GM's camera view draws the picture.
         */
        fun of(pixels: IntArray, width: Int, height: Int, centreFraction: Double = 0.6, step: Int = 4): FrameStats {
            require(pixels.size >= width * height) { "pixel buffer too small" }
            val x0 = ((1 - centreFraction) / 2 * width).toInt()
            val y0 = ((1 - centreFraction) / 2 * height).toInt()
            val x1 = width - x0
            val y1 = height - y0
            var n = 0
            var sum = 0.0
            var sumSq = 0.0
            var bright = 0
            var y = y0
            while (y < y1) {
                var x = x0
                val row = y * width
                while (x < x1) {
                    val c = pixels[row + x]
                    val r = (c shr 16) and 0xff
                    val g = (c shr 8) and 0xff
                    val b = c and 0xff
                    val luma = 0.299 * r + 0.587 * g + 0.114 * b
                    sum += luma
                    sumSq += luma * luma
                    if (luma > 16) bright++
                    n++
                    x += step
                }
                y += step
            }
            if (n == 0) return FrameStats(0.0, 0.0, 0.0)
            val mean = sum / n
            val variance = (sumSq / n - mean * mean).coerceAtLeast(0.0)
            return FrameStats(mean, bright.toDouble() / n, kotlin.math.sqrt(variance))
        }
    }
}
