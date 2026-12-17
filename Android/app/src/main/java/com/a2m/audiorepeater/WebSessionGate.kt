package com.a2m.audiorepeater

/** Stop cancels its own session, including a Play command still in transit. */
internal class WebSessionGate(cancelled: Set<String> = emptySet()) {
    val cancelled = LinkedHashSet(cancelled)
    var active: String? = null
        private set
    private var generation = 0
    fun bindGeneration(value: Int) { generation = value }
    fun start(id: String) {
        require(id !in cancelled) { "Playback cancelled." }
        active = id
    }
    fun stop(id: String, currentGeneration: Int = generation): Boolean {
        cancelled.add(id)
        while (cancelled.size > 128) cancelled.remove(cancelled.first())
        return active == id && currentGeneration == generation
    }
}
