package dev.colorcode.app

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
}
