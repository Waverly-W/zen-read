package com.zenread.data.feeds.save

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageScalingTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun ftyp(brand: String) = byteArrayOf(0, 0, 0, 0x20) + "ftyp".toByteArray() + brand.toByteArray() + ByteArray(8)

    @Test
    fun classifies() {
        assertEquals(ImageScaling.Kind.RASTER, ImageScaling.classify(bytes(0xFF, 0xD8, 0xFF, 0xE0)))
        assertEquals(ImageScaling.Kind.RASTER, ImageScaling.classify(bytes(0x89, 'P'.code, 'N'.code, 'G'.code, 0x0D, 0x0A, 0x1A, 0x0A)))
        assertEquals(ImageScaling.Kind.KEEP, ImageScaling.classify("GIF89a....".toByteArray()))
        assertEquals(ImageScaling.Kind.KEEP, ImageScaling.classify("<?xml version=\"1.0\"?><svg xmlns=\"\"/>".toByteArray()))
        assertEquals(ImageScaling.Kind.CONVERT, ImageScaling.classify(ftyp("avif")))
        assertEquals(ImageScaling.Kind.CONVERT, ImageScaling.classify(ftyp("heic")))
        assertEquals(ImageScaling.Kind.UNKNOWN, ImageScaling.classify(ftyp("isom")))
        assertEquals(ImageScaling.Kind.UNKNOWN, ImageScaling.classify(bytes(1, 2, 3)))
    }

    @Test
    fun scalesOnlyAboveLimit() {
        assertFalse(ImageScaling.needsScaling(1600, 900))
        assertTrue(ImageScaling.needsScaling(900, 1601))
        assertEquals(1600 to 900, ImageScaling.fit(1600, 900))
        assertEquals(1600 to 1200, ImageScaling.fit(4000, 3000))
        assertEquals(400 to 1600, ImageScaling.fit(1000, 4000))
        assertEquals(1600 to 1, ImageScaling.fit(100000, 10))
    }

    @Test
    fun sampleSizeKeepsAtLeastTarget() {
        assertEquals(1, ImageScaling.sampleSize(1600, 1000))
        assertEquals(1, ImageScaling.sampleSize(3000, 2000))
        assertEquals(2, ImageScaling.sampleSize(3200, 2000))
        assertEquals(4, ImageScaling.sampleSize(8000, 6000))
    }
}
