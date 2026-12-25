package dev.colorcode.app

import dev.colorcode.core.CodeException
import org.junit.Assert.*
import org.junit.Test

class ImageLoadingTest {
    @Test fun decodeAllocationFailureIsRecoverableWithoutRecyclingUncreatedBitmap() {
        var recycled = false
        val error = assertThrows(IllegalStateException::class.java) {
            loadImage<Unit, Unit>({ throw OutOfMemoryError("injected decode") }, { recycled = true }, {})
        }
        assertEquals("Insufficient memory to load image", error.message)
        assertFalse(recycled)
    }

    @Test fun pixelAllocationFailureRecyclesBitmapAndReachesRetainedFailureDelivery() {
        var recycled = 0
        var delivered: Exception? = null
        var busy: String? = null
        val work = RetainedWork<Any>({ it() }, { it() }, { busy = it })
        work.attach(Any())
        work.submit("Loading", {
            loadImage({ 42 }, { assertEquals(42, it); recycled++ }) {
                throw OutOfMemoryError("injected pixel allocation")
            }
        }, { _: Nothing -> fail() }, { delivered = it })
        assertEquals(1, recycled)
        assertEquals(IllegalStateException::class.java, delivered?.javaClass)
        assertEquals("Insufficient memory to load image", delivered?.message)
        assertNull(busy)
    }

    @Test fun normalResultAndUnrelatedFailuresPreserveIdentityAndCleanup() {
        var recycled = 0
        val value = Any()
        assertSame(value, loadImage({ 42 }, { recycled++ }) { value })
        for (failure in listOf(IllegalArgumentException("ordinary"), AssertionError("fatal"),
            LinkageError("fatal"), StackOverflowError("fatal"))) {
            val actual = assertThrows(failure.javaClass) {
                loadImage<Int, Unit>({ 42 }, { recycled++ }) { throw failure }
            }
            assertSame(failure, actual)
        }
        assertEquals(5, recycled)
    }

    private val plenty = 1L shl 30

    @Test fun largePhotosGetASharperSecondAttempt() {
        assertEquals(listOf(1), imageSamples(2048, 1536, plenty))
        assertEquals(listOf(2, 1), imageSamples(2592, 1944, plenty))
        assertEquals(listOf(2, 1), imageSamples(4096, 4096, plenty))
        assertEquals(listOf(4, 2), imageSamples(8000, 6000, plenty))
        assertEquals(listOf(8, 4), imageSamples(16384, 100, plenty))
        // The decoder may round 8193 / 2 up to 4097, which the reader would reject.
        assertEquals(listOf(4), imageSamples(8193, 100, plenty))
    }

    @Test fun sharperAttemptIsSkippedWhenMemoryIsShort() {
        assertEquals(listOf(2), imageSamples(4000, 3000, 70_000_000))
        assertEquals(listOf(2, 1), imageSamples(4000, 3000, 73_000_000))
    }

    @Test fun sharperAttemptRunsOnlyAfterAnUnreadableCode() {
        val tried = mutableListOf<Int>()
        assertEquals("read", readAtSamples(listOf(2, 1)) { tried += it; "read" })
        assertEquals(listOf(2), tried)
        tried.clear()
        assertEquals("sharp", readAtSamples(listOf(2, 1)) { tried += it; if (it == 2) throw CodeException("blurred") else "sharp" })
        assertEquals(listOf(2, 1), tried)
        tried.clear()
        assertThrows(IllegalStateException::class.java) {
            readAtSamples(listOf(2, 1)) { tried += it; throw IllegalStateException("Insufficient memory to load image") }
        }
        assertEquals(listOf(2), tried)
    }

    @Test fun firstReadingErrorSurvivesAFailedSharperAttempt() {
        val first = CodeException("first")
        for (second in listOf(CodeException("second"), IllegalStateException("Insufficient memory to load image")))
            assertSame(first, assertThrows(CodeException::class.java) {
                readAtSamples(listOf(2, 1)) { throw if (it == 2) first else second }
            })
    }
}
