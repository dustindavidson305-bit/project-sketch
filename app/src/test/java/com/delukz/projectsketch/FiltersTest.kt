package com.delukz.projectsketch

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FiltersTest {

    private fun px(r: Int, g: Int, b: Int, a: Int = 255) = Filters.argb(a, r, g, b)

    @Test fun luminanceBlackWhite() {
        assertEquals(0, Filters.luminance(px(0, 0, 0)))
        assertEquals(255, Filters.luminance(px(255, 255, 255)))
        assertTrue(Filters.luminance(px(0, 255, 0)) > Filters.luminance(px(255, 0, 0)))
    }

    @Test fun stencilThreshold() {
        assertEquals(px(255, 255, 255), Filters.stencilPixel(px(200, 200, 200), 128))
        assertEquals(px(0, 0, 0), Filters.stencilPixel(px(50, 50, 50), 128))
        // exactly at threshold goes white; alpha preserved
        assertEquals(px(255, 255, 255, 90), Filters.stencilPixel(px(128, 128, 128, 90), 128))
        assertEquals(px(0, 0, 0), Filters.stencilPixel(px(127, 127, 127), 128))
    }

    @Test fun posterizeLevels() {
        assertEquals(0, Filters.posterizeValue(0, 5))
        assertEquals(255, Filters.posterizeValue(255, 5))
        assertEquals(128, Filters.posterizeValue(130, 5))   // steps 0,64,128,191,255
        assertEquals(64, Filters.posterizeValue(70, 5))
        assertEquals(255, Filters.posterizeValue(200, 2))
        assertEquals(0, Filters.posterizeValue(100, 2))
    }

    @Test fun shadingIsGreyAndPosterized() {
        val out = Filters.shadingPixel(px(255, 0, 0), 5) // lum ~76 -> step 64
        assertEquals(px(64, 64, 64), out)
    }

    @Test fun lightnessDirections() {
        assertEquals(100, Filters.lightnessChannel(100, 0))
        assertTrue(Filters.lightnessChannel(100, 100) > 200)
        assertEquals(255, Filters.lightnessChannel(255, 100))
        assertEquals(0, Filters.lightnessChannel(100, -100))
        assertEquals(0, Filters.lightnessChannel(0, 50))     // black stays black when lightening
        assertTrue(Filters.lightnessChannel(100, 50) > 100)
        assertTrue(Filters.lightnessChannel(100, -50) < 100)
    }

    @Test fun brightnessAdditive() {
        assertEquals(100, Filters.brightnessChannel(100, 0))
        assertEquals(255, Filters.brightnessChannel(200, 100))
        assertEquals(0, Filters.brightnessChannel(50, -100))
        assertEquals(151, Filters.brightnessChannel(100, 20)) // +51
    }

    @Test fun contrastPunch() {
        assertEquals(100, Filters.contrastChannel(100, 0))
        assertTrue(Filters.contrastChannel(200, 50) > 200)
        assertTrue(Filters.contrastChannel(50, 50) < 50)
        assertTrue(Filters.contrastChannel(200, -50) < 200)
        assertEquals(128, Filters.contrastChannel(128, 80)) // mid-grey anchored
    }

    @Test fun invertAndSepia() {
        assertEquals(px(0, 255, 128), Filters.invertPixel(px(255, 0, 127)))
        val sepia = Filters.sepiaPixel(px(128, 128, 128))
        assertTrue(Filters.red(sepia) > Filters.blue(sepia)) // warm tint
        assertEquals(255, Filters.alpha(sepia))
    }

    @Test fun outlineFindsEdge() {
        // 5x5: left half black, right half white -> vertical edge in middle columns
        val w = 5; val h = 5
        val pixels = IntArray(w * h) { i ->
            val x = i % w
            if (x < 2) px(0, 0, 0) else px(255, 255, 255)
        }
        val out = Filters.outline(pixels, w, h, 100)
        assertEquals(px(255, 255, 255), out[0])            // border white
        assertEquals(px(0, 0, 0), out[2 * w + 1])          // edge column black
        assertEquals(px(0, 0, 0), out[2 * w + 2])
        // flat image: no lines
        val flat = Filters.outline(IntArray(w * h) { px(120, 120, 120) }, w, h, 100)
        assertTrue(flat.all { it == px(255, 255, 255) })
    }

    @Test fun applyPipelineStencilPlusInvert() {
        val pixels = intArrayOf(px(10, 10, 10), px(240, 240, 240))
        val stencil = Filters.apply(pixels, 2, 1,
            Filters.Settings(mode = Filters.Mode.STENCIL, threshold = 128))
        assertArrayEquals(intArrayOf(px(0, 0, 0), px(255, 255, 255)), stencil)
        val inverted = Filters.apply(pixels, 2, 1,
            Filters.Settings(mode = Filters.Mode.STENCIL, threshold = 128, invert = true))
        assertArrayEquals(intArrayOf(px(255, 255, 255), px(0, 0, 0)), inverted)
    }

    @Test fun applyAdjustmentsBeforeStencil() {
        // dark grey 100 with +brightness should cross a 128 stencil threshold
        val pixels = intArrayOf(px(100, 100, 100))
        val plain = Filters.apply(pixels, 1, 1,
            Filters.Settings(mode = Filters.Mode.STENCIL, threshold = 128))
        assertEquals(px(0, 0, 0), plain[0])
        val bright = Filters.apply(pixels, 1, 1,
            Filters.Settings(mode = Filters.Mode.STENCIL, threshold = 128, brightness = 40))
        assertEquals(px(255, 255, 255), bright[0])
    }

    @Test fun applyNoneIsIdentityAtDefaults() {
        val pixels = intArrayOf(px(12, 34, 56), px(200, 150, 100, 77))
        val out = Filters.apply(pixels, 2, 1, Filters.Settings())
        assertArrayEquals(pixels, out)
    }

    @Test fun cropRectMath() {
        assertArrayEquals(intArrayOf(10, 20, 80, 60),
            Filters.cropRect(100, 100, 0.1f, 0.2f, 0.9f, 0.8f))
        // clamped, never empty
        val r = Filters.cropRect(100, 100, -1f, -1f, 2f, 2f)
        assertArrayEquals(intArrayOf(0, 0, 100, 100), r)
        val tiny = Filters.cropRect(100, 100, 0.5f, 0.5f, 0.5f, 0.5f)
        assertTrue(tiny[2] >= 1 && tiny[3] >= 1)
    }

    @Test fun grayscaleEqualChannels() {
        val out = Filters.grayscalePixel(px(10, 200, 60))
        assertEquals(Filters.red(out), Filters.green(out))
        assertEquals(Filters.green(out), Filters.blue(out))
    }
}
