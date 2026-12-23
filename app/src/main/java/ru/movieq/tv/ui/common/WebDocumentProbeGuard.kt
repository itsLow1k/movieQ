package ru.movieq.tv.ui.common

/** Bounds pending JS requests; late callbacks cannot release or overwrite a newer probe. */
class WebDocumentProbeGuard(private val timeoutMs: Long = 3_000L) {
    data class Request(val id: Long, val generation: Long, val url: String, val startedAt: Long)
    private var serial = 0L
    private var pending: Request? = null

    fun begin(generation: Long, url: String, now: Long): Request? {
        val current = pending
        if (current != null && current.generation == generation && current.url == url &&
            now - current.startedAt < timeoutMs) return null
        return Request(++serial, generation, url, now).also { pending = it }
    }

    fun complete(request: Request): Boolean {
        if (pending != request) return false
        pending = null
        return true
    }

    fun accepts(request: Request, generation: Long, url: String?): Boolean =
        pending == request && request.generation == generation && request.url == url

    fun invalidate() { pending = null }
}
