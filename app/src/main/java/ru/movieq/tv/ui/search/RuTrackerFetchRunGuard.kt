package ru.movieq.tv.ui.search

internal class RuTrackerFetchRunGuard {
    private var activeRunId: String? = null

    fun activate(runId: String) {
        activeRunId = runId
    }

    fun accepts(runId: String): Boolean = runId == activeRunId

    fun currentRunId(): String? = activeRunId

    fun invalidate() {
        activeRunId = null
    }
}
