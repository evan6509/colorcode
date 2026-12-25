package dev.colorcode.app

import dev.colorcode.core.PreviewFrame
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Frame dropping and result delivery. Hand-run queues stand in for the decoder and main threads. */
class LiveScannerTest {
    private val decoder = ArrayDeque<() -> Unit>()
    private val main = ArrayDeque<() -> Unit>()
    private val results = mutableListOf<String>()
    private var failures = 0
    private var copies = 0
    private var reads = 0
    private var next: () -> String? = { null }
    private var stopped: () -> Boolean = { false }
    private val scanner = LiveScanner<String>({ decoder.addLast(it) }, { main.addLast(it) },
        { _, stop -> reads++; stopped = stop; next() }, { results += it }, { failures++ })

    private fun offer(usable: Boolean = true) = scanner.offer { copies++; usable }
    private fun ArrayDeque<() -> Unit>.runAll() { while (isNotEmpty()) removeFirst()() }

    @Test fun framesAreDroppedWithoutCopyingWhileOneIsBeingRead() {
        assertTrue(offer())
        repeat(20) { assertFalse(offer()) }
        assertEquals(1, copies); assertEquals(1, decoder.size)
        decoder.runAll()
        assertTrue(offer()); assertEquals(2, copies)
    }

    @Test fun firstResultIsDeliveredOnceAndEndsScanning() {
        next = { "code" }
        offer(); decoder.runAll()
        assertTrue("delivery belongs to the main thread", results.isEmpty())
        assertFalse(offer())
        main.runAll()
        assertEquals(listOf("code"), results)
        assertFalse(offer())
    }

    @Test fun unusableFramesDoNotBlockTheNextOne() {
        assertFalse(offer(usable = false)); assertTrue(decoder.isEmpty())
        assertThrows(IllegalStateException::class.java) { scanner.offer { throw IllegalStateException("image closed") } }
        assertTrue(offer())
    }

    @Test fun resultsNeverRaceAPhoto() {
        next = { "code" }
        offer(); decoder.runAll()
        // Result already on its way to the main thread when the photo is requested.
        scanner.hold(); main.runAll()
        assertTrue(results.isEmpty()); assertFalse(offer())
        assertTrue(stopped())
        // The photo failed, so scanning continues with new frames only.
        scanner.resume(); main.runAll()
        assertTrue(results.isEmpty())
        assertTrue(offer()); decoder.runAll(); main.runAll()
        assertEquals(listOf("code"), results)
    }

    @Test fun aReadSpanningAFailedPhotoIsDiscarded() {
        offer()
        scanner.hold(); scanner.resume()
        assertFalse("still busy", offer())
        next = { "old" }; decoder.runAll(); main.runAll()
        assertTrue(results.isEmpty())
        next = { "new" }; assertTrue(offer()); decoder.runAll(); main.runAll()
        assertEquals(listOf("new"), results)
    }

    @Test fun nothingArrivesAfterClosing() {
        next = { "code" }
        offer(); scanner.close(); decoder.runAll(); main.runAll()
        assertEquals("a waiting frame is not read at all", 0, reads)
        scanner.resume()
        assertFalse(offer()); assertTrue(results.isEmpty())
        val late = LiveScanner<String>({ it() }, { main.addLast(it) }, { _, _ -> "code" }, { results += it }, { failures++ })
        late.offer { true }; late.close(); main.runAll()
        assertTrue(results.isEmpty()); assertEquals(0, failures)
    }

    @Test fun closingTellsAReadInProgressToStop() {
        next = { assertFalse(stopped()); scanner.close(); assertTrue(stopped()); "code" }
        offer(); decoder.runAll(); main.runAll()
        assertEquals(1, reads); assertTrue(results.isEmpty()); assertEquals(0, failures)
    }

    @Test fun anUnexpectedErrorTurnsScanningOffAndIsReportedOnce() {
        for (error in listOf(IllegalStateException("bug"), OutOfMemoryError())) {
            failures = 0
            val broken = LiveScanner<String>({ it() }, { it() }, { _, _ -> throw error }, { results += it }, { failures++ })
            assertTrue(broken.offer { true })
            assertEquals(1, failures); assertFalse(broken.offer { true })
            broken.resume(); assertFalse("stays off after a photo", broken.offer { true })
        }
        assertTrue(results.isEmpty())
    }

    @Test fun oneFrameAtATimeAcrossRealThreads() {
        val executor = Executors.newSingleThreadExecutor()
        val reading = AtomicInteger(); val overlaps = AtomicInteger(); val read = AtomicInteger(); val done = CountDownLatch(1)
        val live = LiveScanner<Int>({ executor.execute(it) }, { it() }, { frame, _ ->
            if (reading.incrementAndGet() != 1) overlaps.incrementAndGet()
            val raster = frame.toRaster()
            // A frame overwritten mid-read would mix brightness levels.
            if (raster.pixels.toSet().size != 1) overlaps.incrementAndGet()
            reading.decrementAndGet()
            if (read.incrementAndGet() == 200) 200 else null
        }, { done.countDown() }, { overlaps.incrementAndGet() })
        try {
            var brightness = 0
            val deadline = System.nanoTime() + 10_000_000_000
            while (done.count > 0 && System.nanoTime() < deadline) {
                brightness = (brightness + 1) and 255
                live.offer { it.copyFrom(16, 16, planes(brightness)) }
            }
            assertTrue(done.await(1, TimeUnit.SECONDS))
            assertEquals(200, read.get()); assertEquals(0, overlaps.get())
        } finally { executor.shutdownNow() }
    }

    private fun planes(y: Int) = listOf(16 to y, 8 to 128, 8 to 128).map { (side, value) ->
        PreviewFrame.Plane(ByteBuffer.wrap(ByteArray(side * side) { value.toByte() }), side, 1)
    }
}
