package dev.colorcode.app

import dev.colorcode.core.PreviewFrame

/**
 * Reads camera frames one at a time until one gives a result. A frame offered while another is being read is
 * dropped before it is copied, never queued, so one reused buffer is enough.
 *
 * [offer] runs on the camera thread and [read] through [execute]. [found] and [failed] run through [dispatch], on
 * the thread that also calls [hold], [resume] and [close]; nothing found before one of those calls arrives after it.
 */
internal class LiveScanner<R : Any>(
    private val execute: (() -> Unit) -> Unit,
    private val dispatch: (() -> Unit) -> Unit,
    private val read: (PreviewFrame, stopped: () -> Boolean) -> R?,
    private val found: (R) -> Unit,
    private val failed: () -> Unit
) {
    private val frame = PreviewFrame()
    private var scanning = true
    private var busy = false
    private var closed = false
    /** Changes whenever results already under way become unwanted. */
    private var round = 0

    /** [copy] fills the frame and says whether it is usable. Returns whether the frame will be read. */
    fun offer(copy: (PreviewFrame) -> Boolean): Boolean {
        val mine = synchronized(this) {
            if (!scanning || busy) return false
            busy = true
            round
        }
        var usable = false
        try { usable = copy(frame) } finally { if (!usable) synchronized(this) { busy = false } }
        if (usable) execute { run(mine) }
        return usable
    }

    private fun run(mine: Int) {
        var broken = false
        val result = try { if (current(mine)) read(frame) { !current(mine) } else null }
            catch (_: Exception) { broken = true; null }
            catch (_: OutOfMemoryError) { broken = true; null } // Photos still work; they decode at a size that fits.
        synchronized(this) {
            busy = false
            if (broken) { closed = true; scanning = false }
            if (round != mine || (result == null && !broken)) return
            scanning = false
        }
        dispatch { if (current(mine)) if (result != null) found(result) else failed() }
    }

    private fun current(mine: Int) = synchronized(this) { round == mine }

    /** Stop reading while a photo is taken, discarding any result not yet delivered. */
    fun hold() = synchronized(this) { round++; scanning = false }

    /** Continue with new frames after a photo failed. */
    fun resume() = synchronized(this) { if (!closed) { round++; scanning = true } }

    /** Stop for good. */
    fun close() = synchronized(this) { closed = true; round++; scanning = false }
}
