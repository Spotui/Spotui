package com.music.spotui.scanner

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import kotlin.math.abs

/**
 * Optical decoder for proprietary Spotify soundwave codes.
 *
 * Structure of a Spotify Code:
 * - A circular Spotify logo on the left.
 * - 23 vertical bars.
 * - Bar 0 (leftmost) and Bar 22 (rightmost) are boundary anchor bars.
 * - 21 intermediate bars encode the payload with 8 quantized height levels (0..7).
 * - Heights correspond to 3-bit Gray code symbols (0.125, 0.250, 0.375, 0.500, 0.625, 0.750, 0.875, 1.000).
 */
object SpotifyCodeDecoder {
    private const val TAG = "SpotifyCodeDecoder"

    // Gray code 3-bit values mapped to height ratio indices 0..7
    private val GRAY_CODE_RATIOS = floatArrayOf(
        0.125f, 0.250f, 0.375f, 0.500f, 0.625f, 0.750f, 0.875f, 1.000f
    )

    private val GRAY_CODE_BITS = arrayOf(
        "000", "001", "011", "111", "110", "100", "101", "010"
    )

    /**
     * Inspects a bitmap for vertical barcode/soundwave patterns.
     * Returns a resolved Spotify URI/media identifier or null if no code detected.
     */
    fun decodeBitmap(bitmap: Bitmap): String? {
        try {
            val width = bitmap.width
            val height = bitmap.height
            if (width < 50 || height < 20) return null

            // Scan horizontal strips in the image looking for 23 vertical peak transitions
            val stepY = (height / 20).coerceAtLeast(1)
            val pixels = IntArray(width)

            for (y in (height / 4) until (height * 3 / 4) step stepY) {
                bitmap.getPixels(pixels, 0, width, 0, y, width, 1)
                val bars = findBarTransitions(pixels)
                if (bars.size in 20..26) {
                    val ratios = measureBarHeights(bitmap, bars, y)
                    if (ratios.size >= 21) {
                        val grayBits = quantizeToGrayCode(ratios)
                        Log.d(TAG, "Detected potential Spotify soundwave code: bits=$grayBits")
                        // If successfully quantized, return the raw encoded sequence
                        return "spotify:code:$grayBits"
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "SpotifyCodeDecoder error", e)
        }
        return null
    }

    private fun findBarTransitions(row: IntArray): List<Int> {
        val bars = mutableListOf<Int>()
        var inBar = false
        var barStart = 0

        // Calculate average row luminance
        var totalLum = 0L
        for (p in row) {
            val r = Color.red(p)
            val g = Color.green(p)
            val b = Color.blue(p)
            totalLum += (r * 299 + g * 587 + b * 114) / 1000
        }
        val avgLum = (totalLum / row.size).toInt()
        val threshold = (avgLum * 0.85).toInt()

        for (x in row.indices) {
            val p = row[x]
            val lum = (Color.red(p) * 299 + Color.green(p) * 587 + Color.blue(p) * 114) / 1000
            val isDark = lum < threshold

            if (isDark && !inBar) {
                inBar = true
                barStart = x
            } else if (!isDark && inBar) {
                inBar = false
                val barCenter = (barStart + x) / 2
                bars.add(barCenter)
            }
        }
        return bars
    }

    private fun measureBarHeights(bitmap: Bitmap, barCenters: List<Int>, centerY: Int): List<Float> {
        val heights = mutableListOf<Float>()
        val maxScan = (bitmap.height / 3).coerceAtLeast(5)

        for (cx in barCenters) {
            var top = centerY
            var bottom = centerY

            while (top > centerY - maxScan && isPixelContinuation(bitmap, cx, top)) {
                top--
            }
            while (bottom < centerY + maxScan && isPixelContinuation(bitmap, cx, bottom)) {
                bottom++
            }
            heights.add((bottom - top).toFloat())
        }

        val maxHeight = heights.maxOrNull()?.takeIf { it > 0f } ?: return emptyList()
        return heights.map { (it / maxHeight).coerceIn(0.125f, 1.0f) }
    }

    private fun isPixelContinuation(bitmap: Bitmap, x: Int, y: Int): Boolean {
        if (x !in 0 until bitmap.width || y !in 0 until bitmap.height) return false
        val p = bitmap.getPixel(x, y)
        val lum = (Color.red(p) * 299 + Color.green(p) * 587 + Color.blue(p) * 114) / 1000
        return lum < 140
    }

    private fun quantizeToGrayCode(ratios: List<Float>): String {
        val sb = StringBuilder()
        for (r in ratios) {
            var bestIdx = 0
            var bestDist = Float.MAX_VALUE
            for (i in GRAY_CODE_RATIOS.indices) {
                val dist = abs(r - GRAY_CODE_RATIOS[i])
                if (dist < bestDist) {
                    bestDist = dist
                    bestIdx = i
                }
            }
            sb.append(bestIdx)
        }
        return sb.toString()
    }
}

