package com.delukz.projectsketch

import kotlin.math.abs
import kotlin.math.roundToInt

/** Pure pixel math for Project Sketch filters. Pixels are ARGB ints. No Android deps: unit-testable. */
object Filters {

    enum class Mode(val label: String) {
        NONE("No filter (original)"),
        STENCIL("Stencil (black / white lines)"),
        OUTLINE("Outline (edge detection)"),
        SHADING("Shading (grey levels)"),
        GRAYSCALE("Grayscale"),
        SEPIA("Sepia"),
        INVERT("Invert colours")
    }

    data class Settings(
        val mode: Mode = Mode.NONE,
        val threshold: Int = 128,      // 0..255 stencil / outline cutoff
        val lightness: Int = 0,        // -100..100, shifts toward white/black multiplicatively
        val brightness: Int = 0,       // -100..100, additive
        val contrast: Int = 0,         // -100..100 ("darkness" punch)
        val invert: Boolean = false,
        val shadingLevels: Int = 5     // 2..8 posterize levels
    )

    fun clamp(v: Int) = v.coerceIn(0, 255)
    fun alpha(p: Int) = (p ushr 24) and 0xFF
    fun red(p: Int) = (p shr 16) and 0xFF
    fun green(p: Int) = (p shr 8) and 0xFF
    fun blue(p: Int) = p and 0xFF
    fun argb(a: Int, r: Int, g: Int, b: Int) =
        (clamp(a) shl 24) or (clamp(r) shl 16) or (clamp(g) shl 8) or clamp(b)

    /** Rec.601 luma. */
    fun luminance(p: Int): Int =
        (0.299 * red(p) + 0.587 * green(p) + 0.114 * blue(p)).roundToInt().coerceIn(0, 255)

    fun grayscalePixel(p: Int): Int {
        val y = luminance(p)
        return argb(alpha(p), y, y, y)
    }

    /** Stencil: luminance at/above threshold -> white, below -> black. Alpha preserved. */
    fun stencilPixel(p: Int, threshold: Int): Int {
        val v = if (luminance(p) >= threshold.coerceIn(0, 255)) 255 else 0
        return argb(alpha(p), v, v, v)
    }

    /** Posterize a 0..255 value into [levels] evenly spaced grey steps (includes 0 and 255). */
    fun posterizeValue(v: Int, levels: Int): Int {
        val lv = levels.coerceIn(2, 16)
        val step = 255.0 / (lv - 1)
        val idx = (v.coerceIn(0, 255) / step).roundToInt().coerceIn(0, lv - 1)
        return (idx * step).roundToInt().coerceIn(0, 255)
    }

    fun shadingPixel(p: Int, levels: Int): Int {
        val v = posterizeValue(luminance(p), levels)
        return argb(alpha(p), v, v, v)
    }

    fun invertPixel(p: Int) = argb(alpha(p), 255 - red(p), 255 - green(p), 255 - blue(p))

    fun sepiaPixel(p: Int): Int {
        val r = red(p); val g = green(p); val b = blue(p)
        return argb(
            alpha(p),
            (0.393 * r + 0.769 * g + 0.189 * b).roundToInt(),
            (0.349 * r + 0.686 * g + 0.168 * b).roundToInt(),
            (0.272 * r + 0.534 * g + 0.131 * b).roundToInt()
        )
    }

    /**
     * Lightness -100..100: positive blends toward white, negative scales toward black.
     * (Different feel from additive brightness: preserves pure black when lightening.)
     */
    fun lightnessChannel(v: Int, lightness: Int): Int {
        val l = lightness.coerceIn(-100, 100) / 100.0
        // Positive: gamma lift (pure black/white stay put, mids rise). Negative: scale to black.
        val out = if (l >= 0) 255.0 * Math.pow(v / 255.0, 1.0 - l * 0.85) else v * (1.0 + l)
        return out.roundToInt().coerceIn(0, 255)
    }

    /** Brightness -100..100 maps to -255..255 additive. */
    fun brightnessChannel(v: Int, brightness: Int): Int =
        (v + brightness.coerceIn(-100, 100) * 255 / 100).coerceIn(0, 255)

    /** Contrast -100..100: standard factor formula around mid-grey. */
    fun contrastChannel(v: Int, contrast: Int): Int {
        val c = contrast.coerceIn(-100, 100) * 255 / 100  // -255..255
        val factor = (259.0 * (c + 255)) / (255.0 * (259 - c))
        return (factor * (v - 128) + 128).roundToInt().coerceIn(0, 255)
    }

    fun adjustPixel(p: Int, s: Settings): Int {
        fun ch(v: Int): Int {
            var out = lightnessChannel(v, s.lightness)
            out = brightnessChannel(out, s.brightness)
            out = contrastChannel(out, s.contrast)
            return out
        }
        return argb(alpha(p), ch(red(p)), ch(green(p)), ch(blue(p)))
    }

    /**
     * Sobel edge magnitude on luminance. Returns white background, black lines where
     * magnitude >= threshold (good for tracing). Border pixels are white.
     */
    fun outline(pixels: IntArray, width: Int, height: Int, threshold: Int): IntArray {
        require(pixels.size >= width * height) { "pixel array smaller than w*h" }
        val lum = IntArray(width * height) { luminance(pixels[it]) }
        val out = IntArray(width * height)
        val t = threshold.coerceIn(1, 1020)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val i = y * width + x
                val a = alpha(pixels[i])
                if (x == 0 || y == 0 || x == width - 1 || y == height - 1) {
                    out[i] = argb(a, 255, 255, 255); continue
                }
                val tl = lum[i - width - 1]; val tc = lum[i - width]; val tr = lum[i - width + 1]
                val ml = lum[i - 1]; val mr = lum[i + 1]
                val bl = lum[i + width - 1]; val bc = lum[i + width]; val br = lum[i + width + 1]
                val gx = -tl - 2 * ml - bl + tr + 2 * mr + br
                val gy = -tl - 2 * tc - tr + bl + 2 * bc + br
                val mag = abs(gx) + abs(gy)
                val v = if (mag >= t) 0 else 255
                out[i] = argb(a, v, v, v)
            }
        }
        return out
    }

    /** Full pipeline: adjustments first, then mode, then optional invert. Returns a new array. */
    fun apply(pixels: IntArray, width: Int, height: Int, s: Settings): IntArray {
        var cur = IntArray(pixels.size) { adjustPixel(pixels[it], s) }
        cur = when (s.mode) {
            Mode.NONE -> cur
            Mode.STENCIL -> IntArray(cur.size) { stencilPixel(cur[it], s.threshold) }
            Mode.SHADING -> IntArray(cur.size) { shadingPixel(cur[it], s.shadingLevels) }
            Mode.GRAYSCALE -> IntArray(cur.size) { grayscalePixel(cur[it]) }
            Mode.SEPIA -> IntArray(cur.size) { sepiaPixel(cur[it]) }
            Mode.INVERT -> IntArray(cur.size) { invertPixel(cur[it]) }
            // UI threshold 0..255 scaled to Sobel magnitude range; higher slider = fewer/thicker-cut lines kept
            Mode.OUTLINE -> outline(cur, width, height, (s.threshold.coerceIn(0, 255) * 4).coerceAtLeast(1))
        }
        if (s.invert && s.mode != Mode.INVERT) {
            cur = IntArray(cur.size) { invertPixel(cur[it]) }
        }
        return cur
    }

    /** Crop rectangle (fractions 0..1) -> pixel rect clamped inside the image, at least 1x1. */
    fun cropRect(width: Int, height: Int, left: Float, top: Float, right: Float, bottom: Float): IntArray {
        val l = (left.coerceIn(0f, 1f) * width).toInt().coerceIn(0, width - 1)
        val t = (top.coerceIn(0f, 1f) * height).toInt().coerceIn(0, height - 1)
        val r = (right.coerceIn(0f, 1f) * width).toInt().coerceIn(l + 1, width)
        val b = (bottom.coerceIn(0f, 1f) * height).toInt().coerceIn(t + 1, height)
        return intArrayOf(l, t, r - l, b - t) // x, y, w, h
    }
}
