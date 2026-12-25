package dev.colorcode.app

/** Decides when a capture may stop waiting for focus and take its photo. Camera-thread confined. */
internal class FocusGate {
    private var waiting: Long? = null
    private var triggerFrame: Long? = null

    fun begin(request: Long) { waiting = request; triggerFrame = null }
    fun cancel(request: Long) { if (waiting == request) waiting = null }

    /** The camera started the frame carrying this request's focus trigger; earlier frames say nothing about it. */
    fun triggered(request: Long, frame: Long) { if (waiting == request) triggerFrame = frame }

    /** Returns the request whose photo should be taken now, at most once. Finished means focused or gave up. */
    fun result(frame: Long, focusFinished: Boolean, exposureSearching: Boolean): Long? {
        val request = waiting ?: return null
        val trigger = triggerFrame ?: return null
        if (frame < trigger || !focusFinished || exposureSearching) return null
        waiting = null
        return request
    }

    /** True when the time limit found this request still waiting, so its photo should be taken anyway. */
    fun timedOut(request: Long): Boolean {
        if (waiting != request) return false
        waiting = null
        return true
    }
}
