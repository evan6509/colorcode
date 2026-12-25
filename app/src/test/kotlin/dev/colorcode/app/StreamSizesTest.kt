package dev.colorcode.app

import org.junit.Assert.*
import org.junit.Test

class StreamSizesTest {
    private val sizes = listOf(4032 to 3024, 1920 to 1440, 1920 to 1080, 1440 to 1080, 1280 to 960, 1280 to 720, 960 to 720, 640 to 480, 320 to 240)

    @Test fun matchesThePhotoShapeNear1280() {
        assertEquals(1280 to 960, streamSize(sizes, 4.0 / 3, 2400, 1080))
        assertEquals(1280 to 720, streamSize(sizes, 16.0 / 9, 2400, 1080))
        assertEquals(1280 to 960, streamSize(sizes.shuffled(), 2592.0 / 1944, 2400, 1080))
    }
    @Test fun staysWithinTheSizeEveryDeviceGuarantees() {
        assertEquals(960 to 720, streamSize(sizes, 4.0 / 3, 1600, 720))
        assertEquals("display order does not matter", 960 to 720, streamSize(sizes, 4.0 / 3, 720, 1600))
        assertEquals("1080p applies on larger displays", 1440 to 1080, streamSize(listOf(1440 to 1080, 1920 to 1440), 4.0 / 3, 3200, 1440))
    }
    @Test fun reportsWhenNothingFits() {
        assertNull(streamSize(emptyList(), 4.0 / 3, 2400, 1080))
        assertNull(streamSize(listOf(4032 to 3024), 4.0 / 3, 2400, 1080))
    }
}
