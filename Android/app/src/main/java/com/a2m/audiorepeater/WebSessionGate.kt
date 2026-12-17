package com.a2m.audiorepeater

/** Stop cancels its own session, including a Play command still in transit. */
internal class WebSessionGate(cancelled: Set<String> = emptySet()) {
    val cancelled = LinkedHashSet(cancelled)
    var active: String? = null
        private set
    fun start(id: String) {
        require(id !in cancelled) { "Playback cancelled." }
        active = id
    }
    fun stop(id: String): Boolean {
        cancelled.add(id)
        while (cancelled.size > 128) cancelled.remove(cancelled.first())
        return active == id
    }
}
