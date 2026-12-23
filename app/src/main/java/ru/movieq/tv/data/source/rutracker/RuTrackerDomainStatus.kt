package ru.movieq.tv.data.source.rutracker

internal data class RuTrackerDomainStatus(val kind: Kind, val label: String) {
    enum class Kind { WAITING, CHECKING, AVAILABLE, CHALLENGE, UNAVAILABLE }
}
